# Vivado batch build for the Nexys 4 DDR / Nexys A7-100T.
# Run from the repository root, after `sbt "runMain Nexys4Top"`:
#   vivado -mode batch -source vivado/build.tcl
# The reports written to build/vivado are the numbers for the course abstract:
#   utilization_route.rpt  -> area (LUTs, FFs, BRAM)
#   timing_summary.rpt     -> WNS, the clock frequency is the inverse minimum period

set part   xc7a100tcsg324-1
set top    Nexys4Top
set srcdir generated/nexys4
set outdir build/vivado

file mkdir $outdir

set_param general.maxThreads 4

# only read the directory of the board top level, generated/ also holds HelloWorld.v
# and both files define the same submodules, which would be a duplicate module error
set sources [glob -nocomplain $srcdir/*.v]
if { [llength $sources] == 0 } {
    error "no Verilog found in $srcdir, run: sbt \"runMain Nexys4Top\""
}
read_verilog -sv $sources
read_xdc vivado/Nexys4DDR.xdc

# Fast iteration settings (remove -directive RuntimeOptimized for final course abstract numbers)
synth_design -top $top -part $part -directive RuntimeOptimized
report_utilization -file $outdir/utilization_synth.rpt

opt_design -directive RuntimeOptimized
place_design -directive RuntimeOptimized
# skip phys_opt_design during quick iteration; re-enable for final timing closure
phys_opt_design
route_design -directive RuntimeOptimized
phys_opt_design

report_utilization -file $outdir/utilization_route.rpt
report_timing_summary -max_paths 10 -file $outdir/timing_summary.rpt
report_power -file $outdir/power.rpt
report_drc -file $outdir/drc.rpt

write_bitstream -force $outdir/$top.bit

puts "bitstream written to $outdir/$top.bit"
