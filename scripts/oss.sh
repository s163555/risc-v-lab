#!/usr/bin/env bash
set -euo pipefail

mkdir -p "$HOME/oss-fpga" && cd "$HOME/oss-fpga"
GH="https://github.com"
NCPU=$(nproc 2>/dev/null || sysctl -n hw.ncpu)

CMAKE_EXTRA_ARGS=()
if [ -d "/opt/homebrew" ]; then
  CMAKE_EXTRA_ARGS+=("-DCMAKE_PREFIX_PATH=/opt/homebrew")
fi

# 1. Clone Project X-Ray and Artix-7 database
[ -d prjxray ] || git clone --recursive "${GH}/f4pga/prjxray.git"
[ -d prjxray-db ] || git clone "${GH}/f4pga/prjxray-db.git"

cmake -B prjxray/build -S prjxray \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_BUILD_TYPE=Release \
  "${CMAKE_EXTRA_ARGS[@]}"
cmake --build prjxray/build -j"$NCPU"

# 2. Install Python fasm2frames tools
python3 -m venv "$HOME/oss-fpga/venv"
"$HOME/oss-fpga/venv/bin/pip" install --upgrade pip setuptools wheel
(cd "$HOME/oss-fpga/prjxray" && "$HOME/oss-fpga/venv/bin/pip" install -r requirements.txt)

# 3. Clone and build nextpnr-xilinx
[ -d nextpnr-xilinx ] || git clone --recursive "${GH}/gatecat/nextpnr-xilinx.git"
ln -sfn "$HOME/oss-fpga/prjxray-db" nextpnr-xilinx/xilinx/external/prjxray-db

sed -i.bak 's/ system//g' nextpnr-xilinx/CMakeLists.txt nextpnr-xilinx/bba/CMakeLists.txt

cmake -B nextpnr-xilinx/build -S nextpnr-xilinx \
  -DARCH=xilinx \
  -DBUILD_GUI=OFF \
  -DBUILD_PYTHON=ON \
  -DPython3_EXECUTABLE="$HOME/oss-fpga/venv/bin/python3" \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_BUILD_TYPE=Release \
  "${CMAKE_EXTRA_ARGS[@]}"
cmake --build nextpnr-xilinx/build -j"$NCPU"

# 4. Generate the compact xc7a100t.bin chipdb
mkdir -p "$HOME/oss-fpga/chipdb"
"$HOME/oss-fpga/venv/bin/python3" nextpnr-xilinx/xilinx/python/bbaexport.py \
  --device xc7a100tcsg324-1 \
  --bba "$HOME/oss-fpga/chipdb/xc7a100t.bba"
"$HOME/oss-fpga/nextpnr-xilinx/build/bba/bbasm" -l \
  "$HOME/oss-fpga/chipdb/xc7a100t.bba" \
  "$HOME/oss-fpga/chipdb/xc7a100t.bin"
rm -f "$HOME/oss-fpga/chipdb/xc7a100t.bba"

echo "DONE!"
