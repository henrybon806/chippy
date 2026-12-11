// c++ side of ProgramSimTSI.sv. passes the program name to fesvr
#include <vpi_user.h>
#include <svdpi.h>
#include <cstring>
#include <map>
#include <string>
#include "testchip_tsi.h"

static int parsim_next_id = 0;
static std::map<int, testchip_tsi_t*> parsim_tsis;

extern "C" int parsim_tsi_init(unsigned char fast, const char* program)
{
    static char prog[] = "simulation";
    // fesvr keeps these pointers so copy them
    char* binary = strdup(program);
    char* loadmem = strdup((std::string("+loadmem=") + program).c_str());
    char* argv[4];
    int argc = 0;
    // binary has to go before +loadmem
    argv[argc++] = prog;
    argv[argc++] = binary;
    if (fast) argv[argc++] = loadmem;
    argv[argc] = NULL;

    int id = parsim_next_id++;
    parsim_tsis[id] = new testchip_tsi_t(argc, argv, fast);
    return id;
}

extern "C" int parsim_tsi_tick(
                        int id,
                        unsigned char out_valid,
                        unsigned char *out_ready,
                        int out_bits,

                        unsigned char *in_valid,
                        unsigned char in_ready,
                        int *in_bits)
{
    testchip_tsi_t* tsi = parsim_tsis[id];

    tsi->tick(out_valid, out_bits, in_ready);
    tsi->switch_to_host();

    *in_valid = tsi->in_valid();
    *in_bits = tsi->in_bits();
    *out_ready = tsi->out_ready();

    return tsi->done() ? (tsi->exit_code() << 1 | 1) : 0;
}
