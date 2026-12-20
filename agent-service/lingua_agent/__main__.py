"""Local-only ASGI sidecar. Parent holds stdin open for the lifetime of this process."""
import os
import sys
import socket
import threading
from pathlib import Path

for var in ("LANGCHAIN_TRACING","LANGCHAIN_TRACING_V2","LANGSMITH_TRACING","LANGSMITH_TRACING_V2"):
    os.environ[var]="false"

import uvicorn
from .service import create_app


def main():
    standalone="--standalone" in sys.argv
    secret=os.environ["LINGUA_AGENT_SECRET"] if standalone else sys.stdin.readline().strip()
    directory=Path(os.getenv("LINGUA_AGENT_STATE","agent-state"))
    app=create_app(directory,secret)
    with socket.socket() as listener:
        listener.bind(("127.0.0.1",int(os.getenv("LINGUA_AGENT_PORT","0")) if standalone else 0))
        listener.listen(128)
        server=uvicorn.Server(uvicorn.Config(app,access_log=False,log_level="warning",
                                            proxy_headers=False,ws="none",lifespan="on"))
        if not standalone:
            def watch():
                sys.stdin.read()
                server.should_exit=True
            threading.Thread(target=watch,daemon=True).start()
        print(listener.getsockname()[1],flush=True)
        server.run(sockets=[listener])


if __name__=="__main__":
    main()
