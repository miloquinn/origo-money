#!/bin/zsh
set -eu
cd "${0:A:h}"
umask 077
export MONEY_DIR="$PWD/data"
if [ ! -x .venv/bin/uvicorn ]; then uv sync --frozen --python 3.12; fi
.venv/bin/python -c 'from server import create_app; create_app()'
echo '访问码在 data/owner.key，仅用于本机。关闭此窗口可停止服务。'
echo '打开 http://127.0.0.1:4296/'
open -R "$MONEY_DIR/owner.key"
exec .venv/bin/uvicorn server:create_app --factory --host 127.0.0.1 --port 4296 --no-access-log
