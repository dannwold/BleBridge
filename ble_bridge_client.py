import asyncio, json, websockets

class BridgeBleClient:
    def __init__(self, mac: str, uri: str = "ws://127.0.0.1:8765"):
        self.mac = mac
        self.uri = uri
        self.ws = None
        self.callbacks = {}
        self._rx_task = None

    async def __aenter__(self):
        # Built-in ping/pong keepalive detects hung bridges quickly
        self.ws = await websockets.connect(
            self.uri,
            ping_interval=10,
            ping_timeout=10,
            close_timeout=5,
        )
        await self.ws.send(json.dumps({"cmd": "connect", "mac": self.mac}))
        self._rx_task = asyncio.create_task(self._listen())
        return self

    async def __aexit__(self, *args):
        if self.ws:
            try:
                await self.ws.send(json.dumps({"cmd": "disconnect"}))
                await self.ws.close()
            except Exception:
                pass
        if self._rx_task:
            self._rx_task.cancel()

    async def _listen(self):
        try:
            async for raw in self.ws:
                msg = json.loads(raw)
                ev = msg.get("event")
                if ev == "notify":
                    uuid = msg["uuid"].lower()
                    cb = self.callbacks.get(uuid)
                    if cb:
                        cb(uuid, bytes.fromhex(msg["hex"]))
                elif ev == "services":
                    print("Services ready:", msg["chars"])
                elif ev == "mtu":
                    print("MTU updated:", msg["mtu"])
                elif ev == "kicked":
                    print("Bridge note:", msg.get("msg", "Disconnected by newer client"))
                    break
        except asyncio.CancelledError:
            pass
        except Exception as e:
            print("Bridge connection dropped:", e)

    async def request_mtu(self, value: int = 517):
        await self.ws.send(json.dumps({"cmd": "mtu", "value": value}))

    async def start_notify(self, uuid: str, callback):
        self.callbacks[uuid.lower()] = callback
        await self.ws.send(json.dumps({"cmd": "notify", "uuid": uuid, "enable": True}))

    async def write_gatt_char(self, uuid: str, data: bytes, response: bool = False):
        await self.ws.send(json.dumps({
            "cmd": "write",
            "uuid": uuid,
            "hex": data.hex().upper(),
            "response": response
        }))

# Quick test against your DYO watch
async def test():
    def on_rx(uuid, data):
        print(f"RX [{uuid}]: {data.hex(' ').upper()}")

    async with BridgeBleClient("D8:90:34:EF:F6:24") as client:
        await asyncio.sleep(2)
        await client.start_notify("0000fee1-0000-1000-8000-00805f9b34fb", on_rx)
        await asyncio.sleep(0.15)
        await client.write_gatt_char("0000fee2-0000-1000-8000-00805f9b34fb", bytes.fromhex("FEEA100002"))
        await asyncio.sleep(5)

if __name__ == "__main__":
    asyncio.run(test())
