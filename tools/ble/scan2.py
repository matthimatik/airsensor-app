"""Sammelt mehrere Werbepakete und zeigt Rohdaten + Kandidaten-Offsets.

Aufruf: python scan2.py [Sekunden]
"""
import asyncio
import struct
import sys
from collections import defaultdict

from bleak import BleakScanner

NAME_PREFIXES = ("TP35", "TP39", "TP59", "TP96", "TP97")


async def main(duration: float) -> None:
    packets: dict[str, list] = defaultdict(list)

    def cb(dev, adv):
        name = adv.local_name or ""
        if not name.startswith(NAME_PREFIXES):
            return
        for key, payload in adv.manufacturer_data.items():
            # raw = exakt die Bytes auf der Luft (wenn bleak LE parst):
            raw = key.to_bytes(2, "little") + payload
            packets[dev.address].append((name, key, raw))

    async with BleakScanner(detection_callback=cb, scanning_mode="active"):
        await asyncio.sleep(duration)

    for addr, pkts in packets.items():
        print(f"{addr}: {len(pkts)} Pakete, name={pkts[0][0]!r}")
        keys = {k for _, k, _ in pkts}
        print(f"  mfr-keys: {[hex(k) for k in sorted(keys)]}")
        print("  raw (hex, erste 12):")
        for name, key, raw in pkts[:12]:
            print(f"    {raw.hex(' ')}")
        # Kandidat A: thermopro-ble (data = raw, temp bei [1:3] int16 LE /10)
        print("  Kandidat A (temp=[1:3] int16 LE/10, hum=[3], batt=[4]&3):")
        for name, key, raw in pkts[:8]:
            if len(raw) >= 6:
                t, h = struct.unpack("<hB", raw[1:4])
                print(f"    {raw.hex(' ')}  -> T={t/10:.1f} rH={h} batt={raw[4]&3}")
        # Kandidat B: temp bei [2:4]
        print("  Kandidat B (temp=[2:4] int16 LE/10, hum=[4]):")
        for name, key, raw in pkts[:8]:
            if len(raw) >= 7:
                t, h = struct.unpack("<hB", raw[2:5])
                print(f"    {raw.hex(' ')}  -> T={t/10:.1f} rH={h}")

    if not packets:
        print("Keine TP-Pakete gefangen.")


if __name__ == "__main__":
    dur = float(sys.argv[1]) if len(sys.argv) > 1 else 30.0
    asyncio.run(main(dur))
