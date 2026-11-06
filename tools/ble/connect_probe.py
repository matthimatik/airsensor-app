"""Verbindungsdiagnose: Wo haengt es - Link oder Service-Discovery?

Aufruf: python connect_probe.py
"""
import asyncio
import logging
import sys
import time

from bleak import BleakClient, BleakScanner

ADDR = "DC:90:05:CD:0B:85"

logging.basicConfig(
    level=logging.DEBUG,
    format="%(asctime)s.%(msecs)03d %(levelname)-5s %(message)s",
    datefmt="%H:%M:%S",
    stream=sys.stdout,
)
logging.getLogger("bleak.backends.winrt.scan").setLevel(logging.INFO)
logging.getLogger("bleak.backends.winrt.parser").setLevel(logging.INFO)


async def main() -> None:
    t0 = time.time()
    print(f"[{t0:.0f}] Scanne 10 s ...")
    dev = await BleakScanner.find_device_by_address(ADDR, timeout=10)
    if not dev:
        print("NICHT GEFUNDEN")
        return
    print(f"[{time.time()-t0:.1f}s] Gefunden: {dev.name!r}, connectable-Scan ok")

    for attempt in range(1, 4):
        print(f"\n=== Connect-Versuch {attempt} (timeout 60 s) ===")
        client = BleakClient(dev, timeout=60)
        try:
            t1 = time.time()
            await client.connect()
            print(f"[{time.time()-t0:.1f}s] LINK OK nach {time.time()-t1:.1f}s")
            t1 = time.time()
            services = list(client.services)
            print(f"[{time.time()-t0:.1f}s] Services nach {time.time()-t1:.1f}s: "
                  f"{len(services)}")
            for s in services:
                print(f"    {s.uuid}  chars={[c.uuid for c in s.characteristics]}")
            await client.disconnect()
            print("Ergebnis: Verbindung prinzipiell moeglich")
            return
        except Exception as e:  # noqa: BLE001
            print(f"[{time.time()-t0:.1f}s] FEHLER: {type(e).__name__}: {e}")
            try:
                await client.disconnect()
            except Exception:  # noqa: BLE001
                pass
            await asyncio.sleep(20)


asyncio.run(main())
