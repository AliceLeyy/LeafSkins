"""Offline inspection of Leaf 26.3 build 39. No JVM entrypoint from the server is executed."""
import bz2
import hashlib
import pathlib
import struct
import subprocess
import sys
import tempfile
import zipfile


def check(blob, digest):
    if hashlib.sha256(blob).hexdigest() != digest:
        raise ValueError("Unexpected input or patch result")


def patch_server(old, patch):
    if patch[:8] != b"BSDIFF40":
        raise ValueError("Expected BSDIFF40")
    a, b, size = struct.unpack_from("<qqq", patch, 8)
    controls = bz2.decompress(patch[32:32+a])
    diff = bz2.decompress(patch[32+a:32+a+b])
    extra = bz2.decompress(patch[32+a+b:])
    i = j = k = 0
    out = bytearray()
    for x, y, z in struct.iter_unpack("<qqQ", controls):
        if z >> 63:
            z = -(z - 2**63)
        out.extend((v + old[i+l]) & 255 if 0 <= i+l < len(old) else v
                   for l, v in enumerate(diff[j:j+x]))
        out.extend(extra[k:k+y])
        i += x + z
        j += x
        k += y
    if len(out) != size:
        raise ValueError("Truncated result")
    return out


def verify(leaf, vanilla):
    check(leaf.read_bytes(), "97e9325e3e0ce0c81d476db4020d52ce7490a4bb1a8280940fa0ac0c1ce0bbe2")
    check(vanilla.read_bytes(), "d052f14d7a173734fba553711e5b570162e2f2a313267ee31a21b975a679be64")
    with zipfile.ZipFile(leaf) as release, zipfile.ZipFile(vanilla) as mc:
        old = mc.read("META-INF/versions/26.3/server-26.3.jar")
        patch = release.read("META-INF/versions/26.3/server-26.3.jar.patch")
        out = patch_server(old, patch)
    check(out, "1a28f6d174e10b2bb1c6d022792863c9de355ba5ed071c76a724874502e84e36")
    with tempfile.TemporaryDirectory() as work:
        jar = pathlib.Path(work) / "leaf.jar"
        jar.write_bytes(out)

        def code(name):
            return subprocess.check_output(["javap", "-J-Xmx96m", "-p", "-c", "-classpath", str(jar), name], text=True)

        cp = code("org.bukkit.craftbukkit.entity.CraftPlayer")
        update = cp.split("public void setPlayerProfile(", 1)[1].split("return\n\n", 1)[0]
        if update.count("Method canSee:") != 2 or not all(x in update for x in (
                "sentListPacket", "unregisterEntity:", "trackAndShowEntity:", "refreshPlayer:")):
            raise ValueError("Review visibility and re-tracking")
        refresh = cp.split("private void refreshPlayer();", 1)[1].split("return\n\n", 1)[0]
        if not all(x in refresh for x in ("ClientboundRespawnPacket", "internalTeleport", "sendAllPlayerInfo",
                                          "ClientboundUpdateMobEffectPacket", "sendHealthUpdate")):
            raise ValueError("Review self refresh")
        packet = code("net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket")
        if not all(x in packet for x in ("ADD_PLAYER", "UPDATE_LISTED", "UPDATE_HAT", "INITIALIZE_CHAT", "isListed")):
            raise ValueError("Review tab updates")
        print("Verified patched jar digest, two visibility gates, self refresh calls and tab update references.")


if __name__ == "__main__":
    verify(pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2]))
