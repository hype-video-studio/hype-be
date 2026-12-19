"""One local catalog read or one confirmed installation per process. JSON lines on stdin/stdout."""
import errno
import json
import os
import sys
import threading
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from catalog import InstallError, catalog, libraries
from transfer import Installer


def emit(data):
    print(json.dumps(data, separators=(",", ":")), flush=True)


def main():
    message = json.loads(sys.stdin.buffer.readline(4096))
    stores = libraries(HERE, Path.cwd(), message["drive"])
    if message["command"] == "catalog":
        emit(catalog(stores))
        return
    if message["command"] != "install":
        raise InstallError("INVALID")
    key = message["id"]
    store = next((s for s in stores if key in s.groups), None)
    if not store:
        raise InstallError("INVALID")
    cancelled = threading.Event()

    def listen():
        # EOF also cancels when the owning studio shuts down.
        try:
            os.read(sys.stdin.fileno(), 1)
        finally:
            cancelled.set()

    threading.Thread(target=listen, daemon=True).start()
    Installer(store, emit, cancelled.is_set).run(key, message["revision"], message.get("acceptLow") is True)
    emit({"phase": "DONE"})


if __name__ == "__main__":
    try:
        main()
    except InstallError as error:
        emit({"phase": "FAILED", "error": str(error)})
    except FileExistsError:
        emit({"phase": "FAILED", "error": "CONFLICT"})
    except OSError as error:
        emit({"phase": "FAILED", "error": "SHORT" if error.errno in (errno.ENOSPC, errno.EDQUOT) else "DISK"})
    except Exception:
        emit({"phase": "FAILED", "error": "UNAVAILABLE"})
