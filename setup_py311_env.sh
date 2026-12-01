#!/usr/bin/env bash
set -euo pipefail

# ============================================================
# OpenMetadata Python 3.11 环境初始化脚本
# 适用场景: Ubuntu 20.04 / WSL2，系统默认 Python 3.8
# 使用 pyenv 安装 Python 3.11，并在项目目录创建 venv
# ============================================================

PROJECT_ROOT="$(cd "$(dirname "$0")" && pwd)"
VENV_DIR="$PROJECT_ROOT/env"
PYTHON_VERSION="3.11"

RED='\033[0;31m'
GREEN='\033[0;32m'
NC='\033[0m'

log()  { printf "${GREEN}[OK]${NC} %s\n" "$*"; }
err()  { printf "${RED}[ERR]${NC} %s\n" "$*" >&2; exit 1; }

# ---- step 1: 安装 pyenv ----
setup_pyenv() {
    if command -v pyenv &>/dev/null; then
        log "pyenv 已安装: $(pyenv --version)"
        return
    fi

    log "安装编译依赖..."
    sudo apt-get update -qq
    sudo apt-get install -y -qq \
        build-essential libssl-dev zlib1g-dev libbz2-dev \
        libreadline-dev libsqlite3-dev wget curl llvm \
        libncurses5-dev libncursesw5-dev xz-utils tk-dev \
        libffi-dev liblzma-dev

    log "安装 pyenv..."
    curl -fsSL https://pyenv.run | bash

    export PYENV_ROOT="$HOME/.pyenv"
    export PATH="$PYENV_ROOT/bin:$PATH"
    eval "$(pyenv init -)"

    # 写入 shell 配置（永久生效）
    for rc in "$HOME/.zshrc" "$HOME/.bashrc"; do
        if [ -f "$rc" ] && ! grep -q "PYENV_ROOT" "$rc" 2>/dev/null; then
            {
                echo ''
                echo '# pyenv'
                echo 'export PYENV_ROOT="$HOME/.pyenv"'
                echo 'export PATH="$PYENV_ROOT/bin:$PATH"'
                echo 'eval "$(pyenv init -)"'
            } >> "$rc"
        fi
    done

    log "pyenv 安装完成"
}

# ---- step 2: 安装 Python 3.11 ----
install_python() {
    setup_pyenv

    export PYENV_ROOT="$HOME/.pyenv"
    export PATH="$PYENV_ROOT/bin:$PATH"
    eval "$(pyenv init -)"

    if pyenv versions --bare | grep -q "^$PYTHON_VERSION\."; then
        log "Python $PYTHON_VERSION 已安装"
    else
        log "编译安装 Python $PYTHON_VERSION（需要几分钟）..."
        pyenv install "$PYTHON_VERSION"
    fi

    PYTHON_BIN=$(pyenv prefix "$PYTHON_VERSION")/bin/python3
    log "Python 路径: $PYTHON_BIN"
}

# ---- step 3: 创建项目 venv ----
create_venv() {
    PYTHON_BIN=$(pyenv prefix "$PYTHON_VERSION")/bin/python3

    if [ -d "$VENV_DIR" ]; then
        CURRENT_VER=$("$VENV_DIR/bin/python" --version 2>&1 || true)
        if echo "$CURRENT_VER" | grep -q "^Python 3\.11"; then
            log "venv 已存在且版本正确: $CURRENT_VER"
            return
        fi
        log "删除旧 venv: $CURRENT_VER"
        rm -rf "$VENV_DIR"
    fi

    log "创建 Python $PYTHON_VERSION venv: $VENV_DIR"
    "$PYTHON_BIN" -m venv "$VENV_DIR"
    log "venv 创建完成"
}

# ---- step 4: 安装项目依赖 ----
install_deps() {
    log "激活 venv..."
    source "$VENV_DIR/bin/activate"

    log "升级 pip..."
    pip install --upgrade pip -q

    log "安装 ingestion 开发依赖..."
    cd "$PROJECT_ROOT/ingestion"
    make install_dev
    make generate
    cd "$PROJECT_ROOT"

    log "所有依赖安装完成"
}

# ---- main ----
main() {
    echo "============================================"
    echo " OpenMetadata Python 3.11 环境初始化"
    echo "============================================"
    echo ""

    install_python
    create_venv

    echo ""
    echo "============================================"
    echo " 环境就绪，请手动激活:"
    echo "   source env/bin/activate"
    echo "============================================"
}

main "$@"
