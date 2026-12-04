#include <assert.h>
#include <stdio.h>
#include <string.h>

static char console[512];
static size_t used;

static void kprint(const char* message) {
    size_t length = strlen(message);
    assert(length < sizeof(console) - used);
    memcpy(console + used, message, length + 1);
    used += length;
}

static void kprint_color(const char* message, unsigned char color) {
    (void)color;
    kprint(message);
}

#include "llm.c"

static void clear_console(void) {
    used = 0;
    console[0] = 0;
}

static void expect(const char* text) {
    assert(strstr(console, text) != NULL);
    clear_console();
}

static void write_word(unsigned char* bytes, unsigned int word) {
    for (int i = 0; i < 4; i++) bytes[i] = (unsigned char)(word >> (8 * i));
}

int main(void) {
    unsigned char copy[sizeof(fray_llm_demo) + 1];
    cmd_ask("hi");
    expect("No native model loaded.");
    cmd_load_model("demo.bin");
    expect("Available embedded model: demo.");
    cmd_load_model("demo");
    expect("Loaded FRLM demo model (synthetic test weights).");
    assert(config.n_heads == 2 && config.n_kv_heads == 1);
    cmd_ask("hi");
    expect("Fraymus: OK\n");
    cmd_ask("???????????????");
    expect("Fraymus: OK\n");
    cmd_ask("????????????????");
    expect("Prompt exceeds the native model context.");

    for (unsigned int size = 0; size < sizeof(fray_llm_demo); size++) {
        assert(!llm_load_model(fray_llm_demo, size));
    }
    memcpy(copy, fray_llm_demo, sizeof(fray_llm_demo));
    copy[sizeof(fray_llm_demo)] = 0;
    assert(!llm_load_model(copy, sizeof(copy)));
    copy[0] = 'X';
    assert(!llm_load_model(copy, sizeof(fray_llm_demo)));
    copy[0] = 'F';
    write_word(copy + 24, 3);
    assert(!llm_load_model(copy, sizeof(fray_llm_demo)));
    write_word(copy + 24, 1);
    copy[36] = 255;
    assert(!llm_load_model(copy, sizeof(fray_llm_demo)));
    copy[36] = 0;
    size_t last_row = sizeof(fray_llm_demo) - 4 * sizeof(float);
    write_word(copy + last_row, 0x7fc00000u);
    assert(!llm_load_model(copy, sizeof(fray_llm_demo)));
    cmd_ask("hi");
    expect("Fraymus: OK\n");

    write_word(copy + last_row, 0x40400000u);
    assert(llm_load_model(copy, sizeof(fray_llm_demo)));
    llm_generate("hi", 1);
    expect("Fraymus: hi\n");
    printf("PASS: demo output, weight-dependent output, context limits, and %zu truncated payloads.\n",
           sizeof(fray_llm_demo));
    return 0;
}
