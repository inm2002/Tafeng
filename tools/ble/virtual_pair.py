"""Three software controllers on a private in-memory link. Line commands come from the JVM probe."""
import asyncio
import collections
import struct
import sys
import traceback

from bumble import core, device, gatt, hci
from bumble.controller import Controller
from bumble.link import LocalLink


class AttCounter:
    """Count ATT opcodes on the central's HCI ACL TX/RX path (fixed ATT CID=4)."""
    def __init__(self, target, counts):
        self.target = target
        self.counts = counts

    def on_packet(self, packet):
        if len(packet) >= 10 and packet[0] == 2 and packet[7:9] == b'\x04\x00':
            self.counts[packet[9]] += 1
        self.target.on_packet(packet)

    def set_packet_sink(self, sink):
        self.target.set_packet_sink(AttCounter(sink, self.counts))


class VirtualPair:
    def __init__(self):
        network = LocalLink()
        self.counts = collections.Counter()

        def node(name, address, monitor=False):
            controller = Controller(name, link=network, public_address=address)
            port = AttCounter(controller, self.counts) if monitor else controller
            return device.Device.with_hci(name, hci.Address(address), port, port)

        self.central = node('Central', 'F0:00:00:00:00:00', True)
        self.sensors = {}
        self.names = {}
        self.sessions = {}
        for name, address, svc, measurement in (
            ('PowerFixture', 'F0:00:00:00:00:01', 0x1818, 0x2A63),
            ('HeartFixture', 'F0:00:00:00:00:02', 0x180D, 0x2A37),
        ):
            dev = node(name, address)
            char = gatt.Characteristic(core.UUID(measurement), gatt.Characteristic.Properties.NOTIFY, 0, b'')
            dev.add_service(gatt.Service(core.UUID(svc), [char]))
            self.sensors[address] = (dev, char)
            self.names[address] = (name, svc)

    async def start(self):
        await self.central.power_on()
        for address, (dev, _) in self.sensors.items():
            await dev.power_on()
            name, svc = self.names[address]
            data = core.AdvertisingData([
                (core.AdvertisingData.FLAGS, b'\x06'),
                (core.AdvertisingData.COMPLETE_LIST_OF_16_BIT_SERVICE_CLASS_UUIDS, struct.pack('<H', svc)),
                (core.AdvertisingData.COMPLETE_LOCAL_NAME, name.encode('ascii')),
            ])
            await dev.start_advertising(advertising_data=bytes(data), auto_restart=True,
                                        advertising_interval_min=60, advertising_interval_max=60)

    async def scan(self):
        found = {}
        ready = asyncio.Event()

        def on_ad(ad):
            uuid_bytes = ad.data.get(core.AdvertisingData.COMPLETE_LIST_OF_16_BIT_SERVICE_CLASS_UUIDS, raw=True)
            name = ad.data.get(core.AdvertisingData.COMPLETE_LOCAL_NAME)
            if uuid_bytes and name:
                mac = ad.address.to_string(with_type_qualifier=False)
                found[mac] = f'{mac},{name},{int.from_bytes(uuid_bytes, "little"):04x}'
                if len(found) == len(self.sensors):
                    ready.set()

        self.central.on('advertisement', on_ad)
        await self.central.start_scanning(legacy=True, active=False)
        try:
            await asyncio.wait_for(ready.wait(), 5)
        finally:
            await self.central.stop_scanning()
            self.central.remove_listener('advertisement', on_ad)
        return ';'.join(found[k] for k in sorted(found))

    async def execute(self, args):
        op = args[0]
        if op == 'SCAN':
            return await self.scan()
        if op == 'COUNTS':
            return ','.join(f'{opcode:02x}={count}' for opcode, count in sorted(self.counts.items()))
        addr = args[1]
        if op == 'CONNECT':
            conn = await self.central.connect(hci.Address(addr), timeout=4)
            closed = asyncio.Event()
            conn.on('disconnection', lambda *_: closed.set())
            self.sessions[addr] = (device.Peer(conn), closed, asyncio.Queue(), {})
            return 'ok'
        if op == 'CLOSE' and addr not in self.sessions:
            return 'ok'
        peer, closed, inbox, fields = self.sessions[addr]
        if op == 'DISCOVER':
            await peer.discover_services()
            service, = peer.get_services_by_uuid(core.UUID(args[2]))
            await peer.discover_characteristics(service=service)
            char, = service.get_characteristics_by_uuid(core.UUID(args[3]))
            await peer.discover_descriptors(characteristic=char)
            desc = char.get_descriptor(core.UUID(0x2902))
            if desc is None or not (char.properties & gatt.Characteristic.Properties.NOTIFY):
                raise RuntimeError('notify characteristic / CCCD missing')
            fields.update(char=char, cccd=desc)
        elif op == 'ENABLE':
            handle = fields['char'].handle
            peer.gatt_client.notification_subscribers.setdefault(handle, set()).add(inbox.put_nowait)
        elif op == 'CCCD':
            desc = fields['cccd']
            await desc.write_value(bytes.fromhex(args[2]), with_response=True)
            return (await desc.read_value()).hex()
        elif op == 'EMIT':
            dev, char = self.sensors[addr]
            # Server respects the client's CCCD. Nothing is delivered if subscription failed.
            await dev.notify_subscribers(char, bytes.fromhex(args[2]))
            return (await asyncio.wait_for(inbox.get(), 3)).hex()
        elif op == 'DROP':
            sensor, _ = self.sensors[addr]
            peripheral_connection, = sensor.connections.values()
            await peripheral_connection.disconnect()
            await asyncio.wait_for(closed.wait(), 3)
            self.sessions.pop(addr)
        elif op == 'CLOSE':
            await peer.connection.disconnect()
            self.sessions.pop(addr)
        else:
            raise ValueError(op)
        return 'ok'


async def main():
    pair = VirtualPair()
    await pair.start()
    print('READY', flush=True)
    while True:
        line = await asyncio.to_thread(sys.stdin.readline)
        if not line or line.strip() == 'QUIT':
            return
        try:
            value = await asyncio.wait_for(pair.execute(line.strip().split()), 10)
            print('OK ' + value, flush=True)
        except Exception as exc:
            traceback.print_exc(file=sys.stderr)
            print('ERROR ' + str(exc), flush=True)


if __name__ == '__main__':
    asyncio.run(main())
