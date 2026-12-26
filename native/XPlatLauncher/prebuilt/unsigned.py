"""Writes a Windows library without its signature: python3 -I unsigned.py <from> <to>

bootstrap.exe loads chrome_elf.dll only when both have the same signature or both have none, and j3's programs have none.
"""
import struct
import sys

data = bytearray(open(sys.argv[1], 'rb').read())
optional = struct.unpack_from('<I', data, 0x3c)[0] + 24
assert struct.unpack_from('<H', data, optional)[0] == 0x20b
place, size = struct.unpack_from('<II', data, optional + 112 + 8 * 4)
assert size and place + size == len(data), 'the signature is not at the end'
struct.pack_into('<II', data, optional + 112 + 8 * 4, 0, 0)
struct.pack_into('<I', data, optional + 64, 0)
open(sys.argv[2], 'wb').write(data[:place])
