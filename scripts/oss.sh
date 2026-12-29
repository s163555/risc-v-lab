#!/usr/bin/env bash
set -euo pipefail

OSS_DIR="$HOME/oss-fpga"
mkdir -p "$OSS_DIR" && cd "$OSS_DIR"
NCPU=$(nproc 2>/dev/null || sysctl -n hw.ncpu)

CMAKE_EXTRA_ARGS=()
if [ -d "/opt/homebrew" ]; then
  CMAKE_EXTRA_ARGS+=("-DCMAKE_PREFIX_PATH=/opt/homebrew")
fi

# Set up required packages
if [[ "$OSTYPE" == "darwin"* ]]; then
  command -v brew >/dev/null || { echo "ERROR: Homebrew is required on macOS (https://brew.sh)"; exit 1; }
  brew install cmake boost eigen python3 yosys sv2v openfpgaloader openocd
elif command -v apt-get >/dev/null 2>&1; then
  sudo apt-get update
  sudo apt-get install -y build-essential cmake libboost-all-dev libeigen3-dev \
    python3 python3-venv python3-dev yosys openfpgaloader curl unzip openocd
  if ! command -v sv2v >/dev/null 2>&1; then
    curl -fsSL "https://github.com/zachjs/sv2v/releases/download/v0.0.13/sv2v-Linux.zip" -o /tmp/sv2v.zip
    sudo unzip -jo /tmp/sv2v.zip "sv2v-Linux/sv2v" -d /usr/local/bin
    rm -f /tmp/sv2v.zip
  fi
fi

# 1. Clone and build openXC7 Project X-Ray + Artix-7 database
[ -d prjxray ] || git clone --recursive "https://github.com/openXC7/prjxray.git"
[ -d prjxray-db ] || git clone "https://github.com/openXC7/prjxray-db.git"

cmake -B prjxray/build -S prjxray \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_BUILD_TYPE=Release \
  "${CMAKE_EXTRA_ARGS[@]}"
cmake --build prjxray/build -j"$NCPU"

# 2. Install Python fasm2frames tools
python3 -m venv "$OSS_DIR/venv"
"$OSS_DIR/venv/bin/pip" install --upgrade pip setuptools wheel Cython
"$OSS_DIR/venv/bin/pip" install --no-build-isolation -e "$OSS_DIR/prjxray"
(cd "$OSS_DIR/prjxray" && "$OSS_DIR/venv/bin/pip" install -r requirements.txt)

# 3. Clone and build openXC7 nextpnr (himbaechel-xilinx) natively
# Note: xc7a50t covers both xc7a50t and xc7a35tcpg236-1 (Basys 3)
[ -d nextpnr ] || git clone --recursive "https://github.com/openXC7/nextpnr.git"

sed -i.bak 's/ system//g' nextpnr/CMakeLists.txt nextpnr/bba/CMakeLists.txt
rm -f nextpnr/CMakeLists.txt.bak nextpnr/bba/CMakeLists.txt.bak

cmake -B nextpnr/build -S nextpnr \
  -DARCH=himbaechel \
  -DHIMBAECHEL_UARCH=xilinx \
  -DHIMBAECHEL_PRJXRAY_DB="$OSS_DIR/prjxray-db" \
  -DHIMBAECHEL_XILINX_DEVICES="xc7a100t;xc7a50t" \
  -DBUILD_GUI=OFF \
  -DBUILD_PYTHON=ON \
  -DPython3_EXECUTABLE="$OSS_DIR/venv/bin/python3" \
  -DXilinxChipdb_Python3_EXECUTABLE="$OSS_DIR/venv/bin/python3" \
  -DCMAKE_INSTALL_PREFIX="$OSS_DIR/install" \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_BUILD_TYPE=Release \
  "${CMAKE_EXTRA_ARGS[@]}"
cmake --build nextpnr/build -j"$NCPU"
cmake --install nextpnr/build

mkdir -p "$OSS_DIR/install/share/nextpnr/himbaechel/xilinx"
for DEV in xc7a50t xc7a100t; do
  CAL_JSON="$OSS_DIR/nextpnr/himbaechel/uarch/xilinx/gen/timing-cal/${DEV}-1.slow.cal.json"
  if [ -f "$CAL_JSON" ]; then
    "$OSS_DIR/venv/bin/python3" "$OSS_DIR/nextpnr/himbaechel/uarch/xilinx/gen/xilinx_gen.py" \
      --xray "$OSS_DIR/prjxray-db/artix7" \
      --device "$DEV" \
      --timing-cal "$CAL_JSON" \
      --bba "$OSS_DIR/nextpnr/build/himbaechel/uarch/xilinx/chipdb-${DEV}.bba"

    "$OSS_DIR/nextpnr/build/bba/bbasm" -l \
      "$OSS_DIR/nextpnr/build/himbaechel/uarch/xilinx/chipdb-${DEV}.bba" \
      "$OSS_DIR/install/share/nextpnr/himbaechel/xilinx/chipdb-${DEV}.bin"
  fi
done
echo "DONE!"
