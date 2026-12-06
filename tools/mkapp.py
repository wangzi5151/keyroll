"""Assemble the KeyRoll APK: AXML manifest + resources.arsc + dex + assets, then sign."""
import argparse
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import apkbuild as A  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

PKG = 'io.keyroll.app'
THEME_NO_BAR = 0x0103022e          # android:style/Theme.Material.NoActionBar
MIPMAP_ICON = 0x7F010000           # our R.mipmap.ic_launcher


def manifest(pkg=PKG, with_icon=True):
    ns = 'android'
    root = A.E('manifest', [
        (ns, 'versionCode', ('int', 1)),
        (ns, 'versionName', ('str', '1.0')),
    ], [
        A.E('uses-sdk', [
            (ns, 'minSdkVersion', ('int', 26)),
            (ns, 'targetSdkVersion', ('int', 34)),
        ]),
        A.E('application', [
            (ns, 'label', ('str', '时轮密钥 KeyRoll')),
            (ns, 'icon', ('ref', MIPMAP_ICON)),
            (ns, 'theme', ('ref', THEME_NO_BAR)),
            (ns, 'allowBackup', ('bool', False)),
            (ns, 'hardwareAccelerated', ('bool', True)),
            (ns, 'largeHeap', ('bool', True)),
            (ns, 'supportsRtl', ('bool', True)),
        ], [
            A.E('activity', [
                (ns, 'name', ('str', '.MainActivity')),
                (ns, 'exported', ('bool', True)),
                (ns, 'screenOrientation', ('int', 1)),
                (ns, 'configChanges', ('hex', 0x0484)),
                (ns, 'theme', ('ref', THEME_NO_BAR)),
            ], [
                A.E('intent-filter', [], [
                    A.E('action', [(ns, 'name', ('str', 'android.intent.action.MAIN'))]),
                    A.E('category', [(ns, 'name', ('str', 'android.intent.category.LAUNCHER'))]),
                ]),
            ]),
        ]),
    ])
    # package attribute must be the first plain attribute of <manifest>
    root.attrs.insert(0, (None, 'package', ('str', pkg)))
    if not with_icon:
        root.children[1].attrs = [a for a in root.children[1].attrs if a[1] != 'icon']
    return root


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--dex', default='build/dex/classes.dex')
    ap.add_argument('--out', default='build/keyroll-unsigned.apk')
    ap.add_argument('--sign', action='store_true')
    ap.add_argument('--keystore', default='build/keyroll.jks')
    ap.add_argument('--alias', default='keyroll')
    ap.add_argument('--storepass', default='keyroll2024')
    ap.add_argument('--pkg', default=PKG)
    ap.add_argument('--no-res', action='store_true')
    a = ap.parse_args()

    os.chdir(ROOT)
    if a.no_res:
        mf = A.axml(manifest(a.pkg, with_icon=False))
        A.build_apk(a.out, mf, None, a.dex, {})
    else:
        res = {'mipmap': {'ic_launcher': ('file', 'res/mipmap/ic_launcher.png')}}
        arsc = A.build_arsc(a.pkg, res)
        mf = A.axml(manifest(a.pkg, with_icon=True))
        A.build_apk(a.out, mf, arsc, a.dex,
                    {'res/mipmap/ic_launcher.png': 'res/mipmap/ic_launcher.png'})
    print('built', a.out, os.path.getsize(a.out), 'bytes')

    if a.sign:
        ensure_keystore(a.keystore, a.alias, a.storepass)
        sdk = os.environ.get('ANDROID_SDK_ROOT', '/workspace/android-sdk')
        jar = os.path.join(sdk, 'build-tools/34.0.0/lib/apksigner.jar')
        signed = a.out.replace('-unsigned', '-signed')
        A.sign(a.out, a.keystore, a.alias, a.storepass, jar, out=signed)
        print('signed', signed, os.path.getsize(signed), 'bytes')


def ensure_keystore(path, alias, storepass):
    if os.path.exists(path):
        return
    os.makedirs(os.path.dirname(path) or '.', exist_ok=True)
    subprocess.run(['keytool', '-genkeypair', '-v', '-keystore', path,
                    '-alias', alias, '-keyalg', 'RSA', '-keysize', '2048',
                    '-validity', '10950', '-storepass', storepass, '-keypass', storepass,
                    '-dname', 'CN=KeyRoll, OU=Lab, O=KeyRoll, L=Earth, C=CN'],
                   check=True, capture_output=True)


if __name__ == '__main__':
    main()
