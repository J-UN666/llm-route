#!/bin/bash
set -eu
cd -- "$(dirname -- "$0")"
export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"
export PATH="${NVM_DIR:-$HOME/.nvm}/versions/node/v$(cat frontend/.nvmrc)/bin:$PWD/release/launcher/node/bin:$PATH"
trap 'echo "启动失败。请检查网络，或安装 Node.js 24 后重试。"; read -r -p "按回车退出…"' ERR
if ! node -v 2>/dev/null | grep -q '^v24\.'; then
  echo "首次启动：正在下载并校验 Node.js 24，仅安装到本项目。"
  arch=$(uname -m)
  if [ "$arch" = x86_64 ]; then arch=x64; fi
  mkdir -p release/launcher
  tmp=$(mktemp -d "$PWD/release/launcher/download.XXXXXX")
  (
    cd "$tmp"
    url=https://nodejs.org/dist/latest-v24.x
    curl -fsSL --retry 2 "$url/SHASUMS256.txt" -o sums
    grep -E "  node-v24\.[0-9]+\.[0-9]+-darwin-${arch}\.tar\.gz$" sums >check
    file=$(awk '{print $2}' check)
    curl -fSL --retry 2 "$url/$file" -o "$file"
    shasum -a 256 -c check
    tar -xzf "$file"
    mv "${file%.tar.gz}" ../node
    unlink "$file"
  )
  export PATH="$PWD/release/launcher/node/bin:$PATH"
fi
trap - ERR
exec node tools/launcher/start.mjs "$@"
