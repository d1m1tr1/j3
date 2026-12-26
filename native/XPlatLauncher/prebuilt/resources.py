"""Gives CEF's bootstrap.exe the icon, version and manifest of the platform's launcher, in the shape that LauncherGenerator can edit.

python3 -I resources.py <bootstrap.exe of CEF> <xplat-launcher.exe of the platform> <where to write>
"""
import struct
import sys

ICON, STRING, GROUP_ICON, VERSION, MANIFEST = 3, 6, 14, 16, 24


class Exe:
    def __init__(self, path):
        self.data = bytearray(open(path, 'rb').read())
        self.pe = struct.unpack_from('<I', self.data, 0x3c)[0]
        assert self.data[self.pe:self.pe + 4] == b'PE\0\0'
        count, size = struct.unpack_from('<H', self.data, self.pe + 6)[0], struct.unpack_from('<H', self.data, self.pe + 20)[0]
        self.optional = self.pe + 24
        assert struct.unpack_from('<H', self.data, self.optional)[0] == 0x20b
        # name -> (where its header is, virtual size, address, size in the file, place in the file)
        self.sections = {}
        for i in range(count):
            at = self.optional + size + 40 * i
            self.sections[self.data[at:at + 8].rstrip(b'\0').decode()] = (at, *struct.unpack_from('<4I', self.data, at + 8))

    def resources(self):
        _, _, address, _, base = self.sections['.rsrc']

        def walk(offset, path):
            named, plain = struct.unpack_from('<HH', self.data, base + offset + 12)
            assert named == 0, 'a resource with a name'
            for i in range(plain):
                key, value = struct.unpack_from('<II', self.data, base + offset + 16 + 8 * i)
                if value >> 31:
                    yield from walk(value & 0x7fffffff, path + (key,))
                else:
                    start, size = struct.unpack_from('<II', self.data, base + value)
                    yield path + (key,), bytes(self.data[base + start - address:base + start - address + size])
        return dict(walk(0, ()))


def section(entries, address):
    """The bytes of a resource section at [address] for (kind, id, language) -> bytes."""
    tree = {}
    for (kind, name, language), data in sorted(entries.items()):
        tree.setdefault(kind, {}).setdefault(name, {})[language] = data
    folders = [tree] + [names for names in tree.values()] + [langs for names in tree.values() for langs in names.values()]
    place, at = {}, 0
    for folder in folders:
        place[id(folder)] = at
        at += 16 + 8 * len(folder)
    leaves = at
    data_at = (leaves + 16 * len(entries) + 7) & ~7
    out, blob, described = bytearray(), bytearray(), bytearray()
    for folder in folders:
        out += struct.pack('<IIHHHH', 0, 0, 0, 0, 0, len(folder))
        for key, value in sorted(folder.items()):
            if isinstance(value, dict):
                out += struct.pack('<II', key, place[id(value)] | 0x80000000)
            else:
                out += struct.pack('<II', key, leaves + len(described))
                described += struct.pack('<4I', address + data_at + len(blob), len(value), 0, 0)
                blob += value + bytes(-len(value) % 8)
    head = out + described
    return bytes(head + bytes(data_at - len(head)) + blob)


def main(bootstrap, launcher, target):
    exe, donor = Exe(bootstrap), Exe(launcher)
    ours = {k: v for k, v in exe.resources().items() if k[0] == STRING}
    ours |= {k: v for k, v in donor.resources().items() if k[0] in (ICON, GROUP_ICON, VERSION, MANIFEST)}
    assert b'8e0f7a12-bfb3-4fe8-b9a5-48fd50a15a9a' in next(v for k, v in ours.items() if k[0] == MANIFEST), 'Chromium needs a program that knows Windows 10'
    data, optional = exe.data, exe.optional
    section_alignment, file_alignment = struct.unpack_from('<II', data, optional + 32)
    up = lambda n, to: (n + to - 1) // to * to
    rsrc, _, address, _, place = exe.sections['.rsrc']
    reloc, reloc_size, _, reloc_raw, reloc_place = exe.sections['.reloc']
    # Both are the last ones, and nothing but the headers says where .reloc is.
    assert sorted(exe.sections.values(), key=lambda s: s[2])[-2:] == [exe.sections['.rsrc'], exe.sections['.reloc']]
    relocations = bytes(data[reloc_place:reloc_place + reloc_raw])
    assert len(data) == reloc_place + reloc_raw, 'something follows the last section'
    content = section(ours, address)
    raw = up(len(content), file_alignment)
    reloc_address = up(address + raw, section_alignment)
    struct.pack_into('<4I', data, rsrc + 8, raw, address, raw, place)
    struct.pack_into('<4I', data, reloc + 8, reloc_size, reloc_address, reloc_raw, place + raw)
    struct.pack_into('<II', data, optional + 112 + 8 * 2, address, raw)
    struct.pack_into('<II', data, optional + 112 + 8 * 5, reloc_address, reloc_size)
    struct.pack_into('<I', data, optional + 56, up(reloc_address + reloc_size, section_alignment))
    struct.pack_into('<I', data, optional + 64, 0)
    result = data[:place] + content.ljust(raw, b'\0') + relocations
    open(target, 'wb').write(result)
    assert Exe(target).resources() == ours


main(*sys.argv[1:])
