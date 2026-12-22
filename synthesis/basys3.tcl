# Vivado batch build for the Basys3.
# Run from the repository root, after `sbt "runMain Nexys4Top"`:
#   vivado -mode batch -source vivado/build.tcl
# The reports written to build/vivado are the numbers for the course abstract:
#   utilization_route.rpt  -> area (LUTs, FFs, BRAM)
#   timing_summary.rpt     -> WNS, the clock frequency is the inverse minimum period

set part   xc7a35tcpg236-1
set top    Basys3Top
set srcdir generated/basys3
set outdir build/vivado

file mkdir $outdir

# only read the directory of the board top level, generated/ also holds HelloWorld.v
# and both files define the same submodules, which would be a duplicate module error
set sources [glob -nocomplain $srcdir/*.v]
if { [llength $sources] == 0 } {
    error "no Verilog found in $srcdir, run: sbt \"runMain Nexys3Top\""
}
read_verilog $sources
read_xdc vivado/Basys3.xdc

synth_design -top $top -part $part
report_utilization -file $outdir/utilization_synth.rpt

opt_design
place_design
# skip phys_opt_design during quick iteration; re-enable for final timing closure
phys_opt_design
route_design
phys_opt_design

report_utilization -file $outdir/utilization_route.rpt
report_timing_summary -max_paths 10 -file $outdir/timing_summary.rpt
report_power -file $outdir/power.rpt
report_drc -file $outdir/drc.rpt

write_bitstream -force $outdir/$top.bit

puts "bitstream written to $outdir/$top.bit"
