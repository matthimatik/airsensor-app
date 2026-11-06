"""Bisect der zuverlaessigen Historiengroesse in EINER Verbindung.

Stufen steigen progressiv (60, 120, 240, ...); die erste Stufe, die
abreisst, beendet die Sitzung (Link stirbt dann meist). Loggt pro Chunk
Groesse und Timing, damit man sieht, ob die Peripherie langsamer wird
oder abrupt abstuerzt.

Aufruf: python gatt_bisect.py
"""
import asyncio
import datetime
import struct
import sys
import time

from bleak import BleakClient, BleakScanner

ADDR = "DC:90:05:CD:0B:85"
UUID_NOTIFY = "00010203-0405-0607-0809-0a0b0c0d2b10"
UUID_WRITE = "00010203-0405-0607-0809-0a0b0c0d2b11"
STAGES = [60, 120, 240, 480, 960, 1440, 2880, 5760, 14400, 28800]


def datetime_cmd(now: datetime.datetime) -> bytes:
    p = bytes([0xA5, now.year % 100, now.month, now.day,
               now.hour, now.minute, now.second, now.weekday() + 1])
    return p + bytes([sum(p) & 0xFF])


def history_cmds(now: datetime.datetime, count: int) -> list[bytes]:
    body = bytes([0x01, 0x09, 0x00, 0x00, 0x00,
                  now.year % 100, now.month, now.day,
                  now.hour, now.minute, now.second,
                  count & 0xFF, (count >> 8) & 0xFF])
    return [bytes.fromhex("cccc0201000001046666"),
            bytes.fromhex("cccc04000000046666"),
            b"\xcc\xcc" + body + bytes([sum(body) & 0xFF]) + b"\x66\x66"]


class Stream:
    def __init__(self) -> None:
        self.buf = bytearray()
        self.chunks = 0
        self.c2 = 0
        self.t_start = 0.0
        self.t_last = 0.0
        self.done = asyncio.Event()
        self.gaps: list[float] = []
        self.sizes: list[int] = []

    def feed(self, data: bytes) -> None:
        now = time.time()
        if self.chunks:
            self.gaps.append((now - self.t_last) * 1000)
        self.t_last = now
        if data[:2] == b"\xcc\xcc":
            self.buf.clear()
            self.buf += data
            self.chunks += 1
            self.sizes.append(len(data))
            print(f"    #{self.chunks} t=+{now - self.t_start:.2f}s len={len(data)} "
                  f"STREAM-START {data[:8].hex(' ')}")
            return
        if not self.buf:
            return
        if data[:1] == b"\xc2":
            self.c2 += 1
            return
        self.buf += data
        self.chunks += 1
        self.sizes.append(len(data))
        print(f"    #{self.chunks} t=+{now - self.t_start:.2f}s len={len(data)} "
              f"total={len(self.buf)}B")
        if bytes(self.buf[-2:]) == b"\x66\x66":
            self.done.set()


def summarize(buf: bytearray, declared_records: int) -> None:
    have = max(0, (len(buf) - 2 - 2 - 5 - 1) // 3)  # ohne Kopf/Ende/Checksum
    print(f"    -> {have}/{declared_records} vollstaendige Eintraege gelesen")
    if have:
        first = struct.unpack_from("<hB", buf, 7)
        print(f"    -> neuester: {first[0]/10:.1f} C {first[1]} %")


async def run_stage(client: BleakClient, count: int) -> bool:
    stream = Stream()

    def on_notify(_sender, data: bytearray) -> None:
        stream.feed(bytes(data))

    await client.start_notify(UUID_NOTIFY, on_notify)
    try:
        now = datetime.datetime.now()
        stream.t_start = time.time()
        stream.t_last = stream.t_start
        for cmd in history_cmds(now, count):
            await client.write_gatt_char(UUID_WRITE, cmd, response=False)
            await asyncio.sleep(0.2)

        deadline = time.time() + (90 if count > 5000 else 45)
        while not stream.done.is_set() and time.time() < deadline:
            silence = time.time() - stream.t_last
            if silence > 12 and stream.chunks:
                print(f"    STILLE {silence:.1f}s – Abbruch dieser Stufe")
                break
            try:
                await asyncio.wait_for(stream.done.wait(), timeout=1.0)
            except asyncio.TimeoutError:
                pass

        buf = stream.buf
        if stream.done.is_set() and bytes(buf[:3]) == b"\xcc\xcc\x01":
            declared = (int.from_bytes(buf[3:6], "little") - 1) // 3
            got = (len(buf) - 10) // 3
            ok = declared == got
            gaps = stream.gaps or [0.0]
            print(f"  [{'OK ' if ok else 'BRUCH'}] count={count}: "
                  f"{got}/{declared} Eintraege, {len(buf)} B, "
                  f"{stream.chunks} Chunks, Chunkgr. {min(stream.sizes)}-"
                  f"{max(stream.sizes)}, Luecke max {max(gaps):.0f} ms / "
                  f"mittel {sum(gaps)/len(gaps):.0f} ms")
            if not ok:
                summarize(buf, declared)
            return ok
        print(f"  [ABBRUCH] count={count}: {len(buf)} B, {stream.chunks} Chunks, "
              f"Chunkgr. {min(stream.sizes) if stream.sizes else 0}-"
              f"{max(stream.sizes) if stream.sizes else 0}")
        if len(buf) >= 6 and bytes(buf[:3]) == b"\xcc\xcc\x01":
            summarize(buf, (int.from_bytes(buf[3:6], "little") - 1) // 3)
        return False
    finally:
        try:
            await client.stop_notify(UUID_NOTIFY)
        except Exception as e:  # noqa: BLE001
            print(f"    stop_notify: {e}")


async def main() -> None:
    dev = await BleakScanner.find_device_by_address(ADDR, timeout=30)
    if not dev:
        print("NICHT GEFUNDEN")
        return
    print(f"Gefunden: {dev.name!r}")
    client = BleakClient(dev, timeout=30)
    await client.connect()
    print(f"Verbunden, MTU={client.mtu_size}")
    try:
        await client.write_gatt_char(
            UUID_WRITE, datetime_cmd(datetime.datetime.now()), response=False)
        await asyncio.sleep(1)
        for count in STAGES:
            print(f"\n=== Stufe {count} ===")
            ok = await run_stage(client, count)
            if not ok:
                print(">>> Da hoert es auf – hoechste zuverlaessige Stufe darunter.")
                break
            await asyncio.sleep(2)
        else:
            print("\n>>> Alle Stufen vollstaendig!")
    finally:
        try:
            await client.disconnect()
            print("Sauber getrennt")
        except Exception as e:  # noqa: BLE001
            print(f"Disconnect: {e}")


if __name__ == "__main__":
    asyncio.run(main())
