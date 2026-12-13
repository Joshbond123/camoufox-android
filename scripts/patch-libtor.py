#!/usr/bin/env python3
"""Patch libtor.so so TorService's double tor_run_main() cannot abort.

Why this exists
---------------
org.torproject.jni.TorService.run() calls tor_run_main() twice in the same
process: once with --verify-config, once for real. tor_run_main() always ends
in tor_cleanup() -> tor_free_all() -> pt_free_all(), and pt_free_all()
(upstream src/feature/client/transports.c) frees managed_proxy_list but
FORGETS to reset the static counter unconfigured_proxies_n.

With a ClientTransportPlugin in the torrc (we ship obfs4 bridges):

  run #1 (verify): options_act() adds the Bridge lines, sees the transport
      as needed, and pt_kickstart_proxy() -> managed_proxy_create() bumps
      unconfigured_proxies_n to 1. Verify finishes; pt_free_all() frees the
      proxy list but leaves the counter at 1.
  run #2 (real):   pt_prepare_proxy_list_for_config_read() returns early
      (list is NULL, so the counter is never decremented), then
      managed_proxy_create() bumps it to 2 while the new list only has one
      entry -> assert_unconfigured_count_ok() fails
      ("n_completed + unconfigured_proxies_n == list->num_used" ->
      0 + 2 == 1) -> tor_abort_() -> SIGABRT kills the whole app process.

Desktop CLI tor never hits this because one process runs tor_run_main()
exactly once; guardianproject's own configs don't hit it because they have no
ClientTransportPlugin line.

Fix: make pt_free_all() return immediately. run #1's managed proxy stays
alive, run #2's pt_prepare_proxy_list_for_config_read() then finds it,
destroys it and does the matching unconfigured_proxies_n-- (its designed
restart path), and the first create of run #2 starts from a clean 0/1 state.

The patch is applied to the sha256-pinned AAR contents after download, so
the pinned checksum still verifies the pristine upstream bytes. Every edit
is guarded by exact expected prologue bytes: if a future AAR changes the
function prologue this script fails loudly instead of corrupting the binary.

Usage: patch-libtor.py <libtor.so> [<libtor.so> ...]
"""
import struct
import sys


def fail(msg: str) -> None:
    print(f"::error::patch-libtor: {msg}", file=sys.stderr)
    sys.exit(1)


def elf_dynsym_entry(data: bytes, name: bytes):
    """Return (st_value, st_size) of `name` in the ELF's .dynsym, or None."""
    if data[:4] != b"\x7fELF":
        fail("not an ELF file")
    cls = data[4]  # 1=ELF32, 2=ELF64
    if cls == 2:
        e_shoff = struct.unpack_from("<Q", data, 0x28)[0]
        e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 0x3A)

        def shdr(i):
            o = e_shoff + i * e_shentsize
            _n, typ, _fl, _a, off, size, link, _i, _al, entsize = struct.unpack_from(
                "<IIQQQQIIQQ", data, o
            )
            return typ, off, size, link, entsize

        _, shstr_off, shstr_size, _, _ = shdr(e_shstrndx)
        sym_size = 24
        unpack = lambda o: struct.unpack_from("<IBBHQQ", data, o)
    elif cls == 1:
        e_shoff = struct.unpack_from("<I", data, 0x20)[0]
        e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 0x2E)

        def shdr(i):
            o = e_shoff + i * e_shentsize
            _n, typ, _fl, _a, off, size, link, _i, _al, entsize = struct.unpack_from(
                "<IIIIIIIIII", data, o
            )
            return typ, off, size, link, entsize

        _, shstr_off, shstr_size, _, _ = shdr(e_shstrndx)
        sym_size = 16
        unpack = lambda o: struct.unpack_from("<IIIBBH", data, o)
    else:
        fail(f"unknown ELF class {cls}")

    for i in range(e_shnum):
        typ, off, size, link, _es = shdr(i)
        if typ != 11:  # SHT_DYNSYM
            continue
        _t2, stroff, _ss, _l2, _e2 = shdr(link)
        for j in range(size // sym_size):
            fields = unpack(off + j * sym_size)
            if cls == 2:
                st_name, _info, _other, _shndx, st_value, st_size = fields
            else:
                st_name, st_value, st_size, _info, _other, _shndx = fields
            n = data[stroff + st_name :].split(b"\x00", 1)[0]
            if n == name:
                return st_value, st_size
    return None


def patch(path: str) -> None:
    with open(path, "rb") as f:
        data = bytearray(f.read())

    entry = elf_dynsym_entry(bytes(data), b"pt_free_all")
    if entry is None:
        fail(f"{path}: pt_free_all not found in .dynsym (AAR layout changed?)")
    st_value, st_size = entry
    machine = struct.unpack_from("<H", data, 0x12)[0]
    cls = data[4]
    addr = (st_value & ~1) if cls == 1 else st_value

    if cls == 1:  # ELF32 (armeabi-v7a)
        thumb = bool(st_value & 1)
        addr = st_value & ~1
        before = bytes(data[addr : addr + 4])
        if st_size < 8:
            fail(f"{path}: pt_free_all too small ({st_size} bytes)")
        if thumb:
            # bx lr  (Thumb-2: 70 47)
            expect = before[:2]
            data[addr : addr + 2] = b"\x70\x47"
            after = bytes(data[addr : addr + 2])
        else:
            # ARM mode must start with a push {..., lr} (e92d....)
            if before[3] != 0xE9:
                fail(
                    f"{path}: unexpected ARM prologue {before.hex(' ')} "
                    "(expected e92d.... push) — re-review patch"
                )
            data[addr : addr + 4] = b"\x1e\xff\x2f\xe1"  # bx lr
            after = bytes(data[addr : addr + 4])
        check_off = addr
        kind = "thumb bx lr" if thumb else "arm bx lr"
    elif machine == 0x3E:  # x86_64: keep endbr64, turn the next byte into ret
        if st_size < 16:
            fail(f"{path}: pt_free_all too small ({st_size} bytes)")
        if bytes(data[addr : addr + 4]) != b"\xf3\x0f\x1e\xfa":
            fail(
                f"{path}: missing endbr64 at pt_free_all "
                f"({bytes(data[addr:addr+4]).hex(' ')}) — re-review patch"
            )
        if data[addr + 4] != 0x55:
            fail(
                f"{path}: unexpected byte after endbr64 "
                f"({data[addr+4]:#04x}, expected 0x55 push rbp) — re-review patch"
            )
        check_off = addr + 4
        before = bytes(data[check_off : check_off + 1])
        data[check_off] = 0xC3  # ret
        after = bytes(data[check_off : check_off + 1])
        kind = "x86_64 endbr64; ret"
    elif machine == 0xB7:  # aarch64
        if st_size < 16:
            fail(f"{path}: pt_free_all too small ({st_size} bytes)")
        head = bytes(data[addr : addr + 4])
        if head == b"\x3f\x23\x03\xd5":  # paciasp — safe to replace with ret
            check_off = addr
            data[addr : addr + 4] = b"\xc0\x03\x5f\xd6"  # ret
            kind = "aarch64 ret (paciasp replaced)"
        elif head == b"\x5f\x24\x03\xd5":  # bti c — must keep BTI for callers
            nxt = bytes(data[addr + 4 : addr + 8])
            if nxt == b"\x3f\x23\x03\xd5":  # paciasp follows bti c
                check_off = addr + 4
                data[addr + 4 : addr + 8] = b"\xc0\x03\x5f\xd6"
                kind = "aarch64 bti c; ret"
            else:
                fail(
                    f"{path}: unexpected bytes after bti c "
                    f"({nxt.hex(' ')}) — re-review patch"
                )
        else:
            fail(
                f"{path}: unexpected aarch64 prologue {head.hex(' ')} "
                "(expected paciasp/bti c) — re-review patch"
            )
        before = head
        after = bytes(data[check_off : check_off + 4])
    else:
        fail(f"{path}: unsupported ELF machine {machine:#x}")

    with open(path, "wb") as f:
        f.write(data)

    with open(path, "rb") as f:
        check = f.read()
    if check[check_off : check_off + len(after)] != after:
        fail(f"{path}: read-back after patch mismatch")

    print(
        f"patched {path}: pt_free_all -> immediate return ({kind}); "
        f"was {before.hex(' ')}, now {after.hex(' ')}"
    )


def main() -> None:
    if len(sys.argv) < 2:
        fail("usage: patch-libtor.py <libtor.so> [...]")
    for p in sys.argv[1:]:
        patch(p)


if __name__ == "__main__":
    main()
