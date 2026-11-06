"""Scan nach ThermoPro-Sensoren und Dekodierung der Werbedaten.

Aufruf: python scan.py [Sekunden]
"""
import asyncio
import struct
import sys
import time

from bleak import BleakScanner

NAME_PREFIXES = ("TP35", "TP39", "TP59", "TP96", "TP97")
BATTERY_LEVEL = {0: 1, 1: 50, 2: 100}


def decode(name: str, mfr_id: int, payload: bytes) -> str | None:
    if not name.startswith(NAME_PREFIXES):
        return None
    # thermopro-ble: mfrId als 2 Byte LE gehoert zum Datenstrom
    data = mfr_id.to_bytes(2, "little") + payload
    if len(data) < 6:
        return f"{name}: zu kurz ({len(data)} Bytes): {data.hex(' ')}"
    out = [f"{name}", f"data[{len(data)}]={data.hex(' ')}"]
    if data[1:4] == b"\xff\xff\xff":
        out.append("ungueltiger Messwert (FF FF FF)")
    else:
        (temp, humi) = struct.unpack("<hB", data[1:4])
        out.append(f"T={temp / 10:.1f} C  rH={humi} %")
    out.append(f"Batt={BATTERY_LEVEL.get(data[4] & 3, '?')} % (byte4=0x{data[4]:02x})")
    return "  ".join(out)


async def main(duration: float) -> None:
    print(f"Scanne {duration:.0f} s ...")
    found: dict[str, str] = {}

    def cb(dev, adv):
        if not adv.service_data and not adv.manufacturer_data and not adv.local_name:
            return
        name = adv.local_name or ""
        for mfr_id, payload in adv.manufacturer_data.items():
            line = decode(name, mfr_id, payload)
            if line:
                found[dev.address] = line
        if name.startswith(NAME_PREFIXES) and dev.address not in found:
            found[dev.address] = f"{name}: keine Manufacturer-Daten"

    async with BleakScanner(detection_callback=cb, scanning_mode="active"):
        await asyncio.sleep(duration)

    print(f"\n{len(found)} ThermoPro-Geraet(e):")
    for addr, line in found.items():
        print(f"  {addr}  {line}")

    if not found:
        print("\nAlle sichtbaren Geraete (Name | RSSI | Manufacturer):")
        for dev, adv in (await BleakScanner.discover(duration, return_adv=True)).values():
            print(f"  {dev.address}  rssi={adv.rssi}  "
                  f"name={adv.local_name!r}  mfr={adv.manufacturer_data}")


if __name__ == "__main__":
    dur = float(sys.argv[1]) if len(sys.argv) > 1 else 15.0
    t0 = time.time()
    asyncio.run(main(dur))
    print(f"({time.time() - t0:.1f} s)")
