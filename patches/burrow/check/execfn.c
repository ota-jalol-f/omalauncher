typedef unsigned long u64;

static long sys3(long n, long a, long b, long c) {
    register long x8 __asm__("x8") = n, x0 __asm__("x0") = a, x1 __asm__("x1") = b, x2 __asm__("x2") = c;
    __asm__ volatile("svc 0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2) : "memory");
    return x0;
}

__attribute__((used)) void entry(u64* sp) {
    u64 argc = sp[0];
    u64* p = sp + 1 + argc + 1;
    while (*p) p++;
    const char* name = "";
    for (p++; p[0]; p += 2)
        if (p[0] == 31) name = (const char*) p[1];
    long n = 0;
    while (name[n]) n++;
    sys3(64, 1, (long) name, n);
    sys3(64, 1, (long) "\n", 1);
    sys3(93, 0, 0, 0);
}

__asm__(".global _start\n_start:\n mov x0, sp\n bl entry\n");
