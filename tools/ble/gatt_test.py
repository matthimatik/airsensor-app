"""Einmaliger GATT-Test: Historie vom TP357S ziehen (pytp357s-Protokoll).

Aufruf: python gatt_test.py [count]
"""
import asyncio
import datetime
import sys
import time

from bleak import BleakClient, BleakScanner

ADDR = "DC:90:05:CD:0B:85"
UUID_NOTIFY = "00010203-0405-0607-0809-0a0b0c0d2b10"
UUID_WRITE = "00010203-0405-0607-0809-0a0b0c0d2b11"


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


def decode(chunks: list[bytes]) -> list[tuple[float, int]]:
    buf = b"".join(chunks)
    if len(buf) < 10 or buf[:3] != b"\xcc\xcc\x01" or buf[-2:] != b"\x66\x66":
        raise ValueError(f"malformed framing ({len(buf)} bytes): "
                         f"{buf[:8].hex(' ')} ... {buf[-4:].hex(' ')}")
    inner = buf[2:-2]
    declared = int.from_bytes(inner[1:4], "little")
    pairs = inner[5:-1]
    if len(pairs) % 3 or declared != len(pairs) + 1:
        raise ValueError(f"length mismatch: declared {declared}, got {len(pairs)+1}")
    if sum(inner[:-1]) & 0xFF != inner[-1]:
        raise ValueError("checksum mismatch")
    return [(int.from_bytes(pairs[i:i+2], "little", signed=True) / 10, pairs[i+2])
            for i in range(0, len(pairs), 3)]


async def fetch(client: BleakClient, count: int, t0: float) -> None:
    chunks: list[bytes] = []
    done = asyncio.Event()

    def on_notify(_sender, data: bytearray) -> None:
        d = bytes(data)
        if d[:2] == b"\xcc\xcc":
            chunks.clear()
            chunks.append(d)
        elif chunks:
            if d[:1] == b"\xc2":
                return
            chunks.append(d)
        if chunks and chunks[-1][-2:] == b"\x66\x66":
            done.set()

    now = datetime.datetime.now()
    await client.write_gatt_char(UUID_WRITE, datetime_cmd(now), response=False)
    await asyncio.sleep(1)
    await client.start_notify(UUID_NOTIFY, on_notify)
    print(f"Sync gesendet, fordere {count} Eintraege an ...")
    req_at = datetime.datetime.now()
    for cmd in history_cmds(now, count):
        await client.write_gatt_char(UUID_WRITE, cmd, response=False)
        await asyncio.sleep(0.2)
    try:
        await asyncio.wait_for(done.wait(), timeout=60)
    except asyncio.TimeoutError:
        print(f"TIMEOUT nach {time.time()-t0:.1f}s: {len(chunks)} Chunks, "
              f"erhalten={b''.join(chunks)[:16].hex(' ')}...")
        return
    finally:
        await client.stop_notify(UUID_NOTIFY)

    readings = decode(chunks)
    fetch_time = req_at.replace(second=0, microsecond=0)
    print(f"\n{len(readings)} Eintraege in {time.time()-t0:.1f}s "
          f"({len(chunks)} Chunks)")
    oldest = fetch_time - datetime.timedelta(minutes=len(readings) - 1)
    print(f"Zeitraum: {oldest:%Y-%m-%d %H:%M} bis {fetch_time:%Y-%m-%d %H:%M}")
    print("Neueste 5:", [(t, h) for t, h in readings[:5]])
    print("Alteste 5:", [(t, h) for t, h in readings[-5:]])
    temps = [t for t, _ in readings if t > -40]
    if temps:
        print(f"Temp min/max: {min(temps):.1f} / {max(temps):.1f} C")


async def main(count: int) -> None:
    print(f"Scanne {ADDR} ...")
    dev = await BleakScanner.find_device_by_address(ADDR, timeout=30)
    if not dev:
        print("Geraet nicht gefunden")
        return
    print(f"Gefunden: {dev.name!r}")

    t0 = time.time()
    client = None
    for attempt in range(1, 4):
        try:
            c = BleakClient(dev, timeout=20)
            await c.connect()
            client = c
            break
        except Exception as e:  # noqa: BLE001
            print(f"Connect-Versuch {attempt} fehlgeschlagen: "
                  f"{type(e).__name__}: {e}")
            await asyncio.sleep(3)
    if client is None:
        print("Keine Verbindung moeglich")
        return
    svcs = list(client.services)
    print(f"Verbunden ({time.time()-t0:.1f}s), {len(svcs)} Services, "
          f"{sum(len(s.characteristics) for s in svcs)} Charakteristiken")
    try:
        await fetch(client, count, t0)
    finally:
        await client.disconnect()


if __name__ == "__main__":
    c = int(sys.argv[1]) if len(sys.argv) > 1 else 28800
    asyncio.run(main(c))
