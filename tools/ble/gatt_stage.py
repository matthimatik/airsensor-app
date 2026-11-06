"""Gestaffelter Historie-Test in EINER Verbindung.

Stufen: 120 -> 1440 -> 28800 Eintraege, mit Chunk-Timing und sauberem
Disconnect (damit der Sensor nicht haengen bleibt).

Aufruf: python gatt_stage.py [max_count]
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
STAGES = [120, 1440, 28800]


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
        self.last_rx = time.time()
        self.first_rx = 0.0
        self.max_gap_ms = 0.0
        self.done = asyncio.Event()
        self.started_at = 0.0

    def feed(self, data: bytes) -> None:
        now = time.time()
        if self.first_rx:
            gap = (now - self.last_rx) * 1000
            if gap > self.max_gap_ms and self.chunks:
                self.max_gap_ms = gap
        self.last_rx = now
        if data[:2] == b"\xcc\xcc":
            self.buf.clear()
            self.buf += data
            self.chunks += 1
            self.first_rx = now
            print(f"    stream start: {data[:10].hex(' ')}")
            return
        if not self.buf:
            return
        if data[:1] == b"\xc2":
            self.c2 += 1
            return
        self.buf += data
        self.chunks += 1
        if self.chunks % 25 == 0:
            print(f"    ... {self.chunks} chunks, {len(self.buf)} B, "
                  f"t={now - self.started_at:.1f}s")
        if bytes(self.buf[-2:]) == b"\x66\x66":
            self.done.set()


async def run_stage(client: BleakClient, count: int) -> bool:
    stream = Stream()
    stream.started_at = time.time()
    stream.last_rx = stream.started_at

    def on_notify(_sender, data: bytearray) -> None:
        stream.feed(bytes(data))

    await client.start_notify(UUID_NOTIFY, on_notify)
    try:
        now = datetime.datetime.now()
        for cmd in history_cmds(now, count):
            await client.write_gatt_char(UUID_WRITE, cmd, response=False)
            await asyncio.sleep(0.2)

        idle = 15.0
        total_budget = 60.0 if count < 20000 else 120.0
        deadline = time.time() + total_budget
        while not stream.done.is_set() and time.time() < deadline:
            silence = time.time() - stream.last_rx
            if silence > idle and stream.chunks:
                print(f"    STILLE {silence:.0f}s nach {stream.chunks} Chunks "
                      f"({len(stream.buf)} B) – breche Stufe ab")
                break
            try:
                await asyncio.wait_for(stream.done.wait(), timeout=1.0)
            except asyncio.TimeoutError:
                pass

        buf = bytes(stream.buf)
        if stream.done.is_set() and buf[:3] == b"\xcc\xcc\x01":
            declared = int.from_bytes(buf[3:6], "little")
            records = (declared - 1) // 3
            got = (len(buf) - 2 - 2 - 5 - 1) // 3
            t = [struct.unpack_from("<h", buf, 8 + i * 2)[0] / 10
                 for i in range(min(5, got))]
            ok = "OK " if records == got else "BRUCH"
            print(f"  [{ok}] count={count}: {got}/{records} Eintraege, "
                  f"{len(buf)} B, {stream.chunks} Chunks, c2={stream.c2}, "
                  f"max. Luecke {stream.max_gap_ms:.0f} ms, "
                  f"t={time.time() - stream.started_at:.1f}s, T={t}")
            return records == got
        print(f"  [BRUCH] count={count}: {len(stream.buf)} B, "
              f"{stream.chunks} Chunks, c2={stream.c2}, fertig={stream.done.is_set()}, "
              f"Kopf={buf[:10].hex(' ')}")
        return False
    finally:
        try:
            await client.stop_notify(UUID_NOTIFY)
        except Exception as e:  # noqa: BLE001
            print(f"    stop_notify: {e}")


async def main(max_count: int) -> None:
    dev = await BleakScanner.find_device_by_address(ADDR, timeout=30)
    if not dev:
        print("NICHT GEFUNDEN")
        return
    print(f"Gefunden: {dev.name!r}")

    client = BleakClient(dev, timeout=30)
    await client.connect()
    print(f"Verbunden, MTU={getattr(client, 'mttu_size', getattr(client, 'mtu_size', '?'))}")
    try:
        # Sync wie in pytp357s: erst sync, dann notify
        await client.write_gatt_char(
            UUID_WRITE, datetime_cmd(datetime.datetime.now()), response=False)
        await asyncio.sleep(1)

        for count in STAGES:
            if count > max_count:
                break
            print(f"\n=== Stufe {count} ===")
            ok = await run_stage(client, count)
            if not ok:
                print("Stufe fehlgeschlagen – stoppe Stufenkette")
                break
            await asyncio.sleep(2)
    finally:
        try:
            await client.disconnect()
            print("\nSauber getrennt")
        except Exception as e:  # noqa: BLE001
            print(f"\nDisconnect: {e}")


if __name__ == "__main__":
    mc = int(sys.argv[1]) if len(sys.argv) > 1 else 28800
    asyncio.run(main(mc))
