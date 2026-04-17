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

# 4. OpenJDK 25
JAVA_VERSION_CHECK=$(java -version 2>&1 | awk -F '"' '/version/ {print $2}' || true)
if [[ "$JAVA_VERSION_CHECK" == *"25"* ]]; then
    SUCCESS "OpenJDK 25 is already installed."
else
    INFO "Downloading and installing OpenJDK 25 JVM..."
    # The URL changes occasionally. As of Early Access builds for JDK 25:
    if [ "$OS" = "Darwin" ]; then
        if [ "$ARCH" = "arm64" ]; then
            JDK_URL="https://download.java.net/java/early_access/jdk25/9/GPL/openjdk-25-ea+9_macos-aarch64_bin.tar.gz"
        else
            JDK_URL="https://download.java.net/java/early_access/jdk25/9/GPL/openjdk-25-ea+9_macos-x64_bin.tar.gz"
        fi
        
        TMP_DIR=$(mktemp -d)
        curl -L $JDK_URL -o "$TMP_DIR/jdk25.tar.gz"
        tar -xzf "$TMP_DIR/jdk25.tar.gz" -C "$TMP_DIR"
        
        INFO "Symlinking OpenJDK 25 to /Library/Java/JavaVirtualMachines/..."
        sudo mv "$TMP_DIR/jdk-25.jdk" /Library/Java/JavaVirtualMachines/ || true
        rm -rf "$TMP_DIR"
        
    elif [ "$OS" = "Linux" ]; then
        if [ "$ARCH" = "aarch64" ]; then
            JDK_URL="https://download.java.net/java/early_access/jdk25/9/GPL/openjdk-25-ea+9_linux-aarch64_bin.tar.gz"
        else
            JDK_URL="https://download.java.net/java/early_access/jdk25/9/GPL/openjdk-25-ea+9_linux-x64_bin.tar.gz"
        fi
        
        TMP_DIR=$(mktemp -d)
        curl -L $JDK_URL -o "$TMP_DIR/jdk25.tar.gz"
        tar -xzf "$TMP_DIR/jdk25.tar.gz" -C "$TMP_DIR"
        
        INFO "Symlinking OpenJDK 25 to /opt/jdk-25..."
        sudo mv "$TMP_DIR/jdk-25" /opt/ || true
        echo "export JAVA_HOME=/opt/jdk-25" >> ~/.bashrc
        echo "export PATH=\$JAVA_HOME/bin:\$PATH" >> ~/.bashrc
        rm -rf "$TMP_DIR"
    fi
    SUCCESS "OpenJDK 25 installed."
fi

INFO "Validating critical paths..."
echo "JAVA_HOME: $(/usr/libexec/java_home -v 25 2>/dev/null || echo '/opt/jdk-25')"
echo "Docker: $(docker --version)"
echo "Node: $(node -v)"
echo "Python: $(python3 --version)"
echo "UV: $(uv --version)"

SUCCESS "Local Environment Setup Complete."
echo "Please reload your shell or run: source ~/.bashrc (or .zshrc) if paths were updated."
