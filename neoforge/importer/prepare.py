"""Compile the local Java 25 launcher and run the official YSM importer offline."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
OFFICIAL_SHA256 = "2e199bb92487acd217304613ce5841461c32dec52c9b8f71ed412adf22af277e"

# Keep the tested classpath order. The launcher shares its library cache between
# the NeoForge 26.3 and Forge 1.20.1 profiles. No dependencies are downloaded.
DEPENDENCIES = """
com.google.code.gson:gson:2.14.0
com.google.guava:failureaccess:1.0.3
com.google.guava:guava:33.6.0-jre
com.mojang:logging:1.7.12
io.netty:netty-buffer:4.1.82.Final
io.netty:netty-common:4.1.82.Final
it.unimi.dsi:fastutil:8.5.18
net.java.dev.jna:jna-platform:5.17.0
net.java.dev.jna:jna:5.17.0
org.apache.logging.log4j:log4j-api:2.26.0
org.apache.logging.log4j:log4j-core:2.26.0
org.apache.logging.log4j:log4j-slf4j2-impl:2.26.0
org.joml:joml:1.10.9
org.lwjgl:lwjgl:3.4.3
org.lwjgl:lwjgl:3.4.3:natives-windows
org.lwjgl:lwjgl:3.4.3:natives-windows-arm64
org.slf4j:slf4j-api:2.0.17
com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava
org.apache.maven:maven-artifact:3.9.9
net.minecraftforge:fmlcore:1.20.1-47.4.20
net.minecraftforge:fmlearlydisplay:1.20.1-47.4.20
net.minecraftforge:fmlloader:1.20.1-47.4.20
net.minecraftforge:forge:1.20.1-47.4.20:client
net.minecraftforge:forge:1.20.1-47.4.20:universal
net.minecraftforge:javafmllanguage:1.20.1-47.4.20
net.minecraftforge:lowcodelanguage:1.20.1-47.4.20
net.minecraftforge:mclanguage:1.20.1-47.4.20
com.electronwill.night-config:core:3.6.4
com.electronwill.night-config:toml:3.6.4
org.apache.commons:commons-lang3:3.22.0
net.minecraft:client:1.20.1-20230612.114412:srg
commons-io:commons-io:2.22.0
""".split()


def dependencies(libraries):
    paths, missing = [], []
    for coordinate in DEPENDENCIES:
        group, artifact, version, *classifier = coordinate.split(":")
        filename = "-".join([artifact, version, *classifier]) + ".jar"
        path = libraries / group.replace(".", "/") / artifact / version / filename
        if path.is_file():
            paths.append(path)
        elif classifier != ["natives-windows-arm64"]:  # Extra classifier in some PCL caches.
            missing.append(coordinate)
    if missing:
        raise FileNotFoundError("Missing JARs in " + str(libraries) + "\n  " + "\n  ".join(missing))
    return paths


def jdk_tool(name, home):
    exe = str(home / "bin" / (name + ".exe")) if home else shutil.which(name)
    if not exe:
        raise FileNotFoundError("Cannot find " + name + ". Set --java-home to your JDK 25 folder.")
    result = subprocess.run([exe, "-version"], check=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if not re.search(rb'(?m)^(?:javac |(?:openjdk|java) version ")25(?:[.+\s"-]|$)', result.stdout):
        raise ValueError(f"Expected JDK 25, check {exe} or pass --java-home.")
    return exe


def run(args):
    sources = [HERE / name for name in ("PrepareModels.java", "AnimWriter.java", "ProgramWriter.java")]
    inputs = args.input.resolve(strict=True)
    output = args.output.resolve()
    if not inputs.is_dir():
        raise ValueError("Provide an input directory.")
    for source in sources:
        if not source.is_file():
            raise FileNotFoundError(f"Keep {source.name} beside prepare.py.")
    if inputs == output:
        raise ValueError("Use a separate output directory to preserve original models.")

    with tempfile.TemporaryDirectory(prefix="openysm-import-") as temp:
        work = Path(temp).resolve()
        # Use exactly the bytes that were checked, even if the source path later changes.
        jar = work / "official.jar"
        shutil.copyfile(args.official, jar)
        with jar.open("rb") as f:
            digest = hashlib.sha256()
            for block in iter(lambda: f.read(1024 * 1024), b""):
                digest.update(block)
        if digest.hexdigest() != OFFICIAL_SHA256:
            raise ValueError(f"Unexpected SHA-256 for {args.official}. Expected {OFFICIAL_SHA256}, got {digest.hexdigest()}.")

        cp = os.pathsep.join(map(str, [jar, work, *dependencies(args.libraries.resolve(strict=True))]))
        home = args.java_home.resolve(strict=True) if args.java_home else None
        javac = jdk_tool("javac", home)
        java = jdk_tool("java", home)
        subprocess.run([javac, "-encoding", "UTF-8", "-proc:none", "--release", "25",
                        "-cp", cp, "-d", work, *sources], cwd=work, check=True)
        dll = work / "ysm.dll"
        with zipfile.ZipFile(jar) as archive, archive.open("META-INF/native/ysm.dll") as src, dll.open("wb") as dest:
            shutil.copyfileobj(src, dest)
        output.mkdir(parents=True, exist_ok=True)
        result = subprocess.run([java, "--enable-native-access=ALL-UNNAMED",
                                 "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                                 "-cp", cp, "PrepareModels", inputs, output, dll], cwd=work)
        return result.returncode


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--libraries", type=Path, required=True, help="PCL .minecraft/libraries folder")
    parser.add_argument("--official", type=Path, default=HERE / "official.jar", help="Official Forge 1.20.1 YSM snap2 JAR")
    parser.add_argument("--input", type=Path, required=True, help="Model input directory")
    parser.add_argument("--output", type=Path, required=True, help="Separate output directory")
    parser.add_argument("--java-home", type=Path, help="JDK 25 installation (default uses PATH)")
    args = parser.parse_args()
    try:
        return run(args)
    except subprocess.CalledProcessError as error:
        print(f"{error.cmd[0]} failed with exit code {error.returncode}", file=sys.stderr)
        return error.returncode
    except (OSError, ValueError, KeyError, zipfile.BadZipFile) as error:
        print(f"prepare.py: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
