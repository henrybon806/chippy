# Load out/FpgaTop.bit onto the first FPGA found over USB-JTAG (volatile:
# lost at power-off). Run on the machine the board is plugged into:
#
#   vivado -mode batch -source program.tcl [-tclargs path/to/FpgaTop.bit]
#
# Then open the board's USB-UART at 115200 8N1 and press the reset button.

set bundle [file dirname [file normalize [info script]]]
set bit [expr {[llength $argv] > 0 ? [lindex $argv 0] : [file join $bundle out FpgaTop.bit]}]
if {![file exists $bit]} { error "bitstream not found: $bit" }

open_hw_manager
connect_hw_server
open_hw_target
set dev [lindex [get_hw_devices xc7a*] 0]
if {$dev eq ""} { error "no Artix-7 device found on the JTAG chain" }
current_hw_device $dev
set_property PROGRAM.FILE $bit $dev
program_hw_devices $dev
puts "INFO: programmed $dev with $bit"
close_hw_target
disconnect_hw_server
close_hw_manager
