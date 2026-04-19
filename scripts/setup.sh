#!/usr/bin/env bash
# ====================================================================================
# TechPulse Development Environment Setup
# ====================================================================================
# This script ensures a reliable local development environment across macOS and Linux.
# It is idempotent and safe to run multiple times.
# ====================================================================================

set -e

# Logging helpers
INFO() { echo -e "\033[1;34m[INFO]\033[0m $@"; }
SUCCESS() { echo -e "\033[1;32m[SUCCESS]\033[0m $@"; }
WARNING() { echo -e "\033[1;33m[WARNING]\033[0m $@"; }
ERROR() { echo -e "\033[1;31m[ERROR]\033[0m $@"; exit 1; }

OS="$(uname -s)"
ARCH="$(uname -m)"

INFO "Detecting operating system... OS=${OS}, Architecture=${ARCH}"

# 1. Package Managers & Docker/OrbStack
if [ "$OS" = "Darwin" ]; then
    if ! command -v brew &> /dev/null; then
        INFO "Installing Homebrew..."
        /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)"
    else
        SUCCESS "Homebrew is already installed."
    fi

    if ! command -v docker &> /dev/null; then
        INFO "Installing OrbStack (Docker for macOS)..."
        brew install orbstack
    else
        SUCCESS "Docker/OrbStack is already installed."
    fi
elif [ "$OS" = "Linux" ]; then
    if ! command -v docker &> /dev/null; then
        INFO "Installing Docker for Linux..."
        sudo apt-get update
        sudo apt-get install -y docker.io docker-compose-v2
        sudo systemctl enable --now docker
        sudo usermod -aG docker $USER
        WARNING "Added $USER to docker group. You may need to logout and login again."
    else
        SUCCESS "Docker is already installed."
    fi
else
    ERROR "Unsupported OS: $OS"
fi

# 2. Node.js
if ! command -v node &> /dev/null; then
    INFO "Installing Node.js..."
    if [ "$OS" = "Darwin" ]; then
        brew install node
    else
        sudo apt-get install -y nodejs npm
    fi
else
    SUCCESS "Node.js is already installed ($(node -v))."
fi

# 3. Python & uv
if ! command -v python3 &> /dev/null; then
    INFO "Installing Python 3..."
    if [ "$OS" = "Darwin" ]; then
        brew install python@3.11
    else
        sudo apt-get install -y python3 python3-pip
    fi
else
    SUCCESS "Python 3 is already installed ($(python3 --version))."
fi

if ! command -v uv &> /dev/null; then
    INFO "Installing uv for Python dependency management..."
    curl -LsSf https://astral.sh/uv/install.sh | sh
    export PATH="$HOME/.cargo/bin:$PATH"
    export PATH="$HOME/.local/bin:$PATH"
else
    SUCCESS "uv is already installed ($(uv --version))."
fi

# 4. OpenJDK 21
JAVA_VERSION_CHECK=$(java -version 2>&1 | awk -F '"' '/version/ {print $2}' || true)
if [[ "$JAVA_VERSION_CHECK" == 21* ]]; then
    SUCCESS "OpenJDK 21 is already installed."
else
    INFO "Installing OpenJDK 21 JVM..."
    if [ "$OS" = "Darwin" ]; then
        brew install openjdk@21
        OPENJDK_PREFIX="$(brew --prefix openjdk@21)"
        INFO "Symlinking OpenJDK 21 to /Library/Java/JavaVirtualMachines/..."
        sudo ln -sfn "$OPENJDK_PREFIX/libexec/openjdk.jdk" /Library/Java/JavaVirtualMachines/openjdk-21.jdk
        export JAVA_HOME=$(/usr/libexec/java_home -v 21)
        export PATH="$JAVA_HOME/bin:$PATH"
    elif [ "$OS" = "Linux" ]; then
        sudo apt-get update
        sudo apt-get install -y openjdk-21-jdk
        export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
        export PATH="$JAVA_HOME/bin:$PATH"
    fi
    SUCCESS "OpenJDK 21 installed."
fi

INFO "Validating critical paths..."
if [ "$OS" = "Darwin" ]; then
    echo "JAVA_HOME: $(/usr/libexec/java_home -v 21 2>/dev/null || echo '/Library/Java/JavaVirtualMachines/openjdk-21.jdk/Contents/Home')"
else
    echo "JAVA_HOME: ${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")}"
fi
echo "Docker: $(docker --version)"
echo "Node: $(node -v)"
echo "Python: $(python3 --version)"
echo "UV: $(uv --version)"

SUCCESS "Local Environment Setup Complete."
echo "Please reload your shell or run: source ~/.bashrc (or .zshrc) if paths were updated."
