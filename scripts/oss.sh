#!/usr/bin/env bash
set -euo pipefail

OSS_DIR="$HOME/oss-fpga"
mkdir -p "$OSS_DIR" && cd "$OSS_DIR"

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
python3 -m venv "$OSS_DIR/venv"
"$OSS_DIR/venv/bin/pip" install --upgrade pip setuptools wheel
(cd "$OSS_DIR/prjxray" && "$OSS_DIR/venv/bin/pip" install -r requirements.txt)

# 3. Clone and build nextpnr-xilinx
[ -d nextpnr-xilinx ] || git clone --recursive "${GH}/gatecat/nextpnr-xilinx.git"
ln -sfn "$OSS_DIR/prjxray-db" nextpnr-xilinx/xilinx/external/prjxray-db

sed -i.bak 's/ system//g' nextpnr-xilinx/CMakeLists.txt nextpnr-xilinx/bba/CMakeLists.txt

cmake -B nextpnr-xilinx/build -S nextpnr-xilinx \
  -DARCH=xilinx \
  -DBUILD_GUI=OFF \
  -DBUILD_PYTHON=ON \
  -DPython3_EXECUTABLE="$OSS_DIR/venv/bin/python3" \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_BUILD_TYPE=Release \
  "${CMAKE_EXTRA_ARGS[@]}"
cmake --build nextpnr-xilinx/build -j"$NCPU"

# 4. Generate the compact xc7a100t.bin chipdb
mkdir -p "$OSS_DIR/chipdb"
"$OSS_DIR/venv/bin/python3" nextpnr-xilinx/xilinx/python/bbaexport.py \
  --device xc7a100tcsg324-1 \
  --bba "$OSS_DIR/chipdb/xc7a100t.bba"
"$OSS_DIR/nextpnr-xilinx/build/bba/bbasm" -l \
  "$OSS_DIR/chipdb/xc7a100t.bba" \
  "$OSS_DIR/chipdb/xc7a100t.bin"
"$OSS_DIR/venv/bin/python3" "$OSS_DIR/nextpnr-xilinx/xilinx/python/bbaexport.py" \
  --device xc7a35tcpg236-1 \
  --bba "$OSS_DIR/chipdb/xc7a35t.bba"
"$OSS_DIR/nextpnr-xilinx/build/bba/bbasm" -l \
  "$OSS_DIR/chipdb/xc7a35t.bba" \
  "$OSS_DIR/chipdb/xc7a35t.bin"
rm -f "$OSS_DIR/chipdb/xc7a35t.bba"
rm -f "$OSS_DIR/chipdb/xc7a100t.bba"

echo "DONE!"

#OSS_DIR="$HOME/oss-fpga"
#"$OSS_DIR/venv/bin/python3" "$OSS_DIR/nextpnr-xilinx/xilinx/python/bbaexport.py" \
#  --device xc7a35tcpg236-1 \
#  --bba "$OSS_DIR/chipdb/xc7a35t.bba"
#"$OSS_DIR/nextpnr-xilinx/build/bba/bbasm" -l \
#  "$OSS_DIR/chipdb/xc7a35t.bba" \
#  "$OSS_DIR/chipdb/xc7a35t.bin"
#rm -f "$OSS_DIR/chipdb/xc7a35t.bba"
