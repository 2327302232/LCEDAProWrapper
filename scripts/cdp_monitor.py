import asyncio
import json
import os
import subprocess
import time
import urllib.request

import websockets

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ADB = os.path.join(ROOT, "android-sdk", "platform-tools", "adb")
SERIAL = os.environ.get("LCEDA_SERIAL", "3aaf9fbd")
PKG = "com.lceda.wrapper"
PORT = 9222
OUT_DIR = os.path.join(ROOT, "build", "debug-logs")
os.makedirs(OUT_DIR, exist_ok=True)
OUT = os.path.join(OUT_DIR, "cdp-events.jsonl")


def ensure_forward():
    pid = subprocess.check_output(
        [ADB, "-s", SERIAL, "shell", "pidof", PKG], text=True
    ).strip()
    if not pid:
        return None
    subprocess.run(
        [ADB, "-s", SERIAL, "forward", f"tcp:{PORT}", f"localabstract:webview_devtools_remote_{pid}"],
        check=True, stdout=subprocess.DEVNULL,
    )
    with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/json/list", timeout=5) as r:
        targets = json.loads(r.read().decode())
    pages = [t for t in targets if t.get("type") == "page"]
    return pages[0]["webSocketDebuggerUrl"] if pages else None


async def monitor():
    with open(OUT, "a", buffering=1) as f:
        while True:
            try:
                ws_url = ensure_forward()
                if not ws_url:
                    await asyncio.sleep(2)
                    continue
                async with websockets.connect(ws_url, max_size=20 * 1024 * 1024) as ws:
                    for i, domain in enumerate(["Page", "Network", "Runtime", "Inspector"], 1):
                        await ws.send(json.dumps({"id": i, "method": f"{domain}.enable"}))
                    f.write(json.dumps({"ts": time.time(), "event": "CONNECTED"}) + "\n")
                    while True:
                        msg = json.loads(await ws.recv())
                        method = msg.get("method", "")
                        params = msg.get("params", {})
                        if method in (
                            "Page.frameNavigated",
                            "Page.frameStartedNavigating",
                            "Page.frameStartedLoading",
                            "Page.frameStoppedLoading",
                            "Page.loadEventFired",
                            "Page.windowOpen",
                            "Page.frameCrashed",
                            "Inspector.targetCrashed",
                            "Runtime.exceptionThrown",
                            "Network.requestWillBeSent",
                            "Network.responseReceived",
                            "Network.loadingFailed",
                            "Runtime.consoleAPICalled",
                        ):
                            if method == "Runtime.consoleAPICalled":
                                args = [a.get("value", a.get("description")) for a in params.get("args", [])]
                                rec = {"ts": time.time(), "m": "console", "type": params.get("type"), "args": args}
                            elif method in ("Network.requestWillBeSent", "Network.responseReceived"):
                                url = params.get("request", {}).get("url") or params.get("response", {}).get("url")
                                if url and url.startswith("data:"):
                                    continue
                                rec = {"ts": time.time(), "m": method, "url": url, "type": params.get("type"), "status": params.get("response", {}).get("status")}
                            else:
                                rec = {"ts": time.time(), "m": method, "p": str(params)[:1500]}
                            f.write(json.dumps(rec, ensure_ascii=False) + "\n")
            except Exception as e:
                f.write(json.dumps({"ts": time.time(), "event": "DISCONNECTED", "err": str(e)}) + "\n")
                await asyncio.sleep(2)


if __name__ == "__main__":
    asyncio.run(monitor())
