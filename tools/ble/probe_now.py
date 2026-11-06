"""Schneller Zustands-Check: Advertisement sichtbar? Verbindung moeglich?

Antwortet auf die Frage, ob eine manuelle Windows-Verbindung im Weg ist.
"""
import asyncio
import time

from bleak import BleakClient, BleakScanner

ADDR = "DC:90:05:CD:0B:85"


async def main() -> None:
    t0 = time.time()
    dev = await BleakScanner.find_device_by_address(ADDR, timeout=20)
    if not dev:
        print(f"NICHT GEFUNDEN nach {time.time() - t0:.1f}s "
              "(Windows haelt vermutlich eine aktive Verbindung)")
        return
    print(f"Werbung sichtbar in {time.time() - t0:.1f}s: {dev.name!r}")

    client = BleakClient(dev, timeout=20)
    try:
        await client.connect()
        print(f"Verbindung MOEGLICH ({time.time() - t0:.1f}s), "
              f"MTU={getattr(client, 'mtu_size', '?')}")
        svcs = client.services
        print(f"Services: {len(list(svcs))}")
    except Exception as e:  # noqa: BLE001
        print(f"Verbindung FEHLGESCHLAGEN: {type(e).__name__}: {e}")
    finally:
        try:
            await client.disconnect()
        except Exception:  # noqa: BLE001
            pass


asyncio.run(main())
