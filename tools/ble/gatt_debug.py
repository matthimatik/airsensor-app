"""Historie mit Chunk-Logging: Wo und wann reisst der Strom ab?

Aufruf: python gatt_debug.py [count] [idle_s]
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


async def main(count: int, idle_s: float) -> None:
    dev = await BleakScanner.find_device_by_address(ADDR, timeout=30)
    if not dev:
        print("NICHT GEFUNDEN")
        return
    print(f"Gefunden: {dev.name!r}")

    state = {"buf": bytearray(), "chunks": 0, "last_rx": 0.0, "t0": 0.0,
             "c2": 0, "done": asyncio.Event(), "retries": 0}

    def on_notify(_sender, data: bytearray) -> None:
        d = bytes(data)
        now = time.time()
        dt = now - state["last_rx"]
        state["last_rx"] = now
        if d[:2] == b"\xcc\xcc":
            state["buf"].clear()
            state["buf"] += d
            state["chunks"] += 1
            print(f"  +STREAM chunk{state['chunks']} len={len(d)} "
                  f"t={now-state['t0']:.1f}s  {d[:10].hex(' ')}")
        elif state["buf"]:
            if d[:1] == b"\xc2":
                state["c2"] += 1
                print(f"  (c2 live interleaved, {state['c2']} total)")
                return
            state["buf"] += d
            state["chunks"] += 1
            total = len(state["buf"])
            print(f"  +chunk{state['chunks']} len={len(d)} dt={dt*1000:.0f}ms "
                  f"total={total}B t={now-state['t0']:.1f}s  {d[:10].hex(' ')}")
        else:
            print(f"  (vor Stream: {d[:8].hex(' ')} len={len(d)})")
            return
        if bytes(state["buf"][-2:]) == b"\x66\x66":
            state["done"].set()

    client = BleakClient(dev, timeout=30)
    await client.connect()
    print("Verbunden")
    try:
        await client.start_notify(UUID_NOTIFY, on_notify)
        now = datetime.datetime.now()
        await client.write_gatt_char(UUID_WRITE, datetime_cmd(now), response=False)
        await asyncio.sleep(1)

        state["t0"] = time.time()
        state["last_rx"] = state["t0"]
        req = datetime.datetime.now()
        for cmd in history_cmds(now, count):
            await client.write_gatt_char(UUID_WRITE, cmd, response=False)
            await asyncio.sleep(0.2)
        print(f"Anfrage raus: {count} Eintraege "
              f"(erwartet ~{count*3+9} B / ~{(count*3+9)/182:.0f} Chunks bei MTU185)")

        # Warten mit Retry: bei Stille erneut cmd3 senden
        while not state["done"].is_set():
            try:
                await asyncio.wait_for(state["done"].wait(), timeout=idle_s)
                break
            except asyncio.TimeoutError:
                state["retries"] += 1
                if state["retries"] > 3:
                    print("STILLE nach 4 Versuchen – abbrechen")
                    break
                print(f"  STILLE {idle_s}s, sende cmd3 erneut "
                      f"(Versuch {state['retries']}) ...")
                state["buf"].clear()
                state["last_rx"] = time.time()
                await client.write_gatt_char(
                    UUID_WRITE, history_cmds(datetime.datetime.now(), count)[2],
                    response=False)

        buf = bytes(state["buf"])
        if buf[:3] == b"\xcc\xcc\x01" and buf[-2:] == b"\x66\x66":
            declared = int.from_bytes(buf[3:6], "little")
            records = (declared - 1) // 3
            got = (len(buf) - 2 - 2 - 5 - 1) // 3
            print(f"\nFERTIG: {records} erwartet, {got} erhalten, "
                  f"{len(buf)} B, {state['chunks']} Chunks, {state['c2']} c2-Pakete")
            temps = struct.unpack(
                f"<{got}h", buf[8:8 + got * 2]) if got else ()
            print("Erste Werte:", [t / 10 for t in temps[:5]])
        else:
            declared = int.from_bytes(buf[3:6], "little") if len(buf) >= 6 else -1
            records = (declared - 1) // 3 if declared > 0 else -1
            got = max(0, (len(buf) - 8) // 3)
            print(f"\nUNVOLLSTAENDIG: {records} erwartet, ~{got} erhalten, "
                  f"{len(buf)} B, {state['chunks']} Chunks, "
                  f"{state['c2']} c2, {state['retries']} Retries")
            print(f"Kopf: {buf[:12].hex(' ')}")
            print(f"Ende: {buf[-8:].hex(' ')}")
    finally:
        try:
            await client.stop_notify(UUID_NOTIFY)
        except Exception as e:  # noqa: BLE001
            print(f"stop_notify fehlgeschlagen: {e}")
        await client.disconnect()


if __name__ == "__main__":
    c = int(sys.argv[1]) if len(sys.argv) > 1 else 120
    idle = float(sys.argv[2]) if len(sys.argv) > 2 else 10.0
    asyncio.run(main(c, idle))
