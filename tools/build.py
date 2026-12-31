#!/usr/bin/env python3
"""Tests the plugin on this computer and builds the ZIP for Kiosk Satellite.

Needs a JDK 17 or newer (JAVA_HOME) and an Android SDK (ANDROID_HOME) with the versions below.
Libraries come from Google Maven and Maven Central and are checked against the hashes below.
"""
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / 'build'
DIST = ROOT / 'dist'
LIMIT = 4 * 1024 * 1024
# Fixed, so that every computer builds the same package.
PLATFORM = 'android-36'
BUILD_TOOLS = '36.0.0'
GOOGLE = 'https://dl.google.com/android/maven2/'
CENTRAL = 'https://repo1.maven.org/maven2/'
LIBS = json.loads((ROOT / 'tools/libraries.json').read_text(encoding='utf-8'))


def tool(name):
    home = os.environ.get('JAVA_HOME')
    return str(Path(home) / 'bin' / name) if home else name


def run(*command):
    subprocess.run([str(c) for c in command], check=True)


def together(*steps):
    """Runs independent steps at the same time and fails if one of them fails."""
    with ThreadPoolExecutor(len(steps)) as pool:
        for step in [pool.submit(s) for s in steps]:
            step.result()


def library(entry):
    """Downloads one library once and returns its class file archive."""
    target = BUILD / 'libs' / Path(entry['path']).name
    if not target.exists():
        target.parent.mkdir(parents=True, exist_ok=True)
        base = CENTRAL if entry.get('repo') == 'central' else GOOGLE
        with urllib.request.urlopen(base + entry['path'], timeout=60) as answer:
            target.write_bytes(answer.read())
    digest = hashlib.sha256(target.read_bytes()).hexdigest()
    if digest != entry['sha256']:
        target.unlink()
        raise SystemExit(f"{entry['path']}: hash {digest} does not match")
    if target.suffix != '.aar':
        return target
    jar = target.with_suffix('.jar')
    with zipfile.ZipFile(target) as aar:
        jar.write_bytes(aar.read('classes.jar'))
    return jar


def add(archive, name, data):
    info = zipfile.ZipInfo(name, date_time=(2020, 1, 1, 0, 0, 0))
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = 0o644 << 16
    archive.writestr(info, data)


def main():
    sdk = Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or 'C:/Android/Sdk')
    platform = sdk / 'platforms' / PLATFORM / 'android.jar'
    r8 = sdk / 'build-tools' / BUILD_TOOLS / 'lib/d8.jar'
    for needed in (platform, r8):
        if not needed.exists():
            raise SystemExit(f'{needed} is missing. Install "platforms;{PLATFORM}" and "build-tools;{BUILD_TOOLS}".')
    runtime = [library(e) for e in LIBS['runtime']]
    testing = [library(e) for e in LIBS['test']]
    for name in ('classes', 'test', 'dex'):
        shutil.rmtree(BUILD / name, ignore_errors=True)
        (BUILD / name).mkdir(parents=True)
    source = lambda folder: sorted((ROOT / folder).rglob('*.java'))

    # The SDK rarely changes, so it is only compiled again when its files did.
    sdk_jar = BUILD / 'sdk.jar'
    mark = BUILD / 'sdk.sha256'
    state = hashlib.sha256(b''.join(f.read_bytes() for f in source('sdk/src'))).hexdigest()
    if not (sdk_jar.exists() and mark.exists() and mark.read_text() == state):
        shutil.rmtree(BUILD / 'sdk', ignore_errors=True)
        (BUILD / 'sdk').mkdir()
        run(tool('javac'), '-nowarn', '--release', '8', '-encoding', 'UTF-8', '-Xlint:-options', '-cp', platform,
            '-d', BUILD / 'sdk', *source('sdk/src'))
        run(tool('jar'), 'cf', sdk_jar, '-C', BUILD / 'sdk', '.')
        mark.write_text(state)
    path = os.pathsep.join(map(str, [sdk_jar, platform, *runtime]))
    run(tool('javac'), '--release', '8', '-encoding', 'UTF-8', '-Xlint:-options', '-cp', path,
        '-d', BUILD / 'classes', *source('src'))

    # The test libraries come first: android.jar only has empty shells of org.json.
    test_path = os.pathsep.join(map(str, [*testing, BUILD / 'classes', platform]))

    def test():
        run(tool('javac'), '-encoding', 'UTF-8', '-cp', test_path, '-d', BUILD / 'test', *source('tests'))
        run(tool('java'), '-cp', os.pathsep.join([str(BUILD / 'test'), test_path]),
            'io.github.temak1238.ksvideo.PlexTest')

    manifest_bytes = (ROOT / 'kiosk-satellite-plugin.json').read_bytes().replace(b'\r\n', b'\n')
    manifest = json.loads(manifest_bytes)
    if f'VERSION = "{manifest["version"]}"' not in \
            (ROOT / 'src/io/github/temak1238/ksvideo/PlexHttp.java').read_text(encoding='utf-8'):
        raise SystemExit('PlexHttp.VERSION and the manifest version differ')
    shrink = [tool('java'), '-cp', r8, 'com.android.tools.r8.R8', '--release', '--min-api', manifest['minAndroidSdk'],
        '--lib', platform, '--lib', sdk_jar, '--pg-conf', ROOT / 'tools/proguard-rules.pro',
        '--pg-map-output', BUILD / 'mapping.txt', '--output', BUILD / 'dex',
        *sorted((BUILD / 'classes').rglob('*.class')), *runtime]
    together(test, lambda: run(*shrink))

    dex = sorted((BUILD / 'dex').glob('*.dex'))
    if sum(f.stat().st_size for f in dex) > LIMIT:
        raise SystemExit('DEX files exceed 4 MB')
    plugin_jar = BUILD / 'plugin.jar'
    with zipfile.ZipFile(plugin_jar, 'w') as archive:
        for f in dex:
            add(archive, f.name, f.read_bytes())
    DIST.mkdir(exist_ok=True)
    package = DIST / f"{manifest['id']}-{manifest['version']}.zip"
    with zipfile.ZipFile(package, 'w') as archive:
        add(archive, 'kiosk-satellite-plugin.json', manifest_bytes)
        add(archive, 'plugin.jar', plugin_jar.read_bytes())
        for name in ('LICENSE', 'NOTICE'):
            data = (ROOT / name).read_bytes()
            if name == 'NOTICE':
                name = 'assets/NOTICE'
            add(archive, name, data)
        add(archive, f"assets/{manifest['icon']}", (ROOT / 'assets' / manifest['icon']).read_bytes())
    if package.stat().st_size > LIMIT:
        raise SystemExit('Package exceeds 4 MB')
    digest = hashlib.sha256(package.read_bytes()).hexdigest()
    package.with_suffix('.zip.sha256').write_text(f'{digest}  {package.name}\n')
    (DIST / 'kiosk-satellite-plugin.json').write_bytes(manifest_bytes)
    print(f'{package}  {package.stat().st_size // 1024} KB (DEX {sum(f.stat().st_size for f in dex) // 1024} KB)')


if __name__ == '__main__':
    sys.exit(main())
