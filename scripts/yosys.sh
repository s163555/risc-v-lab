#!/usr/bin/env bash
set -e

mkdir -p "$HOME/oss-fpga" && cd "$HOME/oss-fpga"

GH="https://github.com"

# 1. Clone Project X-Ray + prebuilt Artix-7 database
[ -d prjxray ] || git clone --recursive "${GH}/f4pga/prjxray.git"
[ -d prjxray-db ] || git clone "${GH}/f4pga/prjxray-db.git"

cmake -B prjxray/build -S prjxray \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_BUILD_TYPE=Release
cmake --build prjxray/build -j$(sysctl -n hw.ncpu)

# Install Python fasm2frames tools
/opt/homebrew/bin/python3.12 -m venv "$HOME/oss-fpga/venv"
"$HOME/oss-fpga/venv/bin/pip" install --upgrade pip setuptools wheel
(cd "$HOME/oss-fpga/prjxray" && "$HOME/oss-fpga/venv/bin/pip" install -r requirements.txt)

# 2. Clone and build nextpnr-xilinx natively for Apple Silicon ARM64
[ -d nextpnr-xilinx ] || git clone --recursive "${GH}/gatecat/nextpnr-xilinx.git"

# Boost 1.89+ removed the compiled boost_system library
sed -i.bak 's/ system//g' nextpnr-xilinx/CMakeLists.txt nextpnr-xilinx/bba/CMakeLists.txt

cmake -B nextpnr-xilinx/build -S nextpnr-xilinx \
  -DARCH=xilinx \
  -DBUILD_GUI=OFF \
  -DBUILD_PYTHON=ON \
  -DPython3_EXECUTABLE="$HOME/oss-fpga/venv/bin/python3" \
  -DCMAKE_PREFIX_PATH="/opt/homebrew" \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_BUILD_TYPE=Release
cmake --build nextpnr-xilinx/build -j$(sysctl -n hw.ncpu)

# 3. Generate the compact xc7a100t.bin chipdb
mkdir -p "$HOME/oss-fpga/chipdb"
"$HOME/oss-fpga/venv/bin/python3" nextpnr-xilinx/xilinx/python/bbaexport.py \
  --device xc7a100tcsg324-1 \
  --bba "$HOME/oss-fpga/chipdb/xc7a100t.bba"
"$HOME/oss-fpga/nextpnr-xilinx/build/bba/bbasm" -l \
  "$HOME/oss-fpga/chipdb/xc7a100t.bba" \
  "$HOME/oss-fpga/chipdb/xc7a100t.bin"
rm -f "$HOME/oss-fpga/chipdb/xc7a100t.bba"

echo "DONE! Native ARM64 nextpnr-xilinx and xc7a100t.bin are ready."