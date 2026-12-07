import os, re, sys
p = 'android/app/src/main/AndroidManifest.xml'
s = open(p).read()
perm = '''<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE"/>
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"/>
    <uses-permission android:name="android.permission.VIBRATE"/>
    '''
svc = '''<service android:name=".OverlayService" android:exported="false" android:foregroundServiceType="specialUse">
            <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="floating overlays"/>
        </service>
    '''
s = s.replace('<application', perm + '<application', 1).replace('</application>', svc + '</application>', 1)
open(p, 'w').write(s)

p = 'android/app/src/main/res/values/styles.xml'
s = open(p).read()
s = s.replace('@drawable/splash', '@android:color/black')
if 'Theme.SplashScreen' in s:
    s = re.sub(r'(<style name="AppTheme.NoActionBarLaunch"[^>]*>)', r'\1\n        <item name="windowSplashScreenBackground">#000000</item>', s, count=1)
open(p, 'w').write(s)

# ---- app icon: black background, glowing L ----
try:
    try:
        from PIL import Image, ImageDraw
    except ImportError:
        import subprocess
        subprocess.run([sys.executable, '-m', 'pip', 'install', '--break-system-packages', 'pillow'], check=True)
        from PIL import Image, ImageDraw
    res = 'android/app/src/main/res'
    full = Image.open('../icon.png').convert('RGBA')
    fg = Image.open('../icon_fg.png').convert('RGBA')
    legacy = {'mdpi': 48, 'hdpi': 72, 'xhdpi': 96, 'xxhdpi': 144, 'xxxhdpi': 192}
    adapt = {'mdpi': 108, 'hdpi': 162, 'xhdpi': 216, 'xxhdpi': 324, 'xxxhdpi': 432}
    for d, n in legacy.items():
        os.makedirs(f'{res}/mipmap-{d}', exist_ok=True)
        im = full.resize((n, n), Image.LANCZOS)
        im.save(f'{res}/mipmap-{d}/ic_launcher.png')
        m = Image.new('L', (n * 4, n * 4), 0)
        ImageDraw.Draw(m).ellipse((0, 0, n * 4 - 1, n * 4 - 1), fill=255)
        m = m.resize((n, n), Image.LANCZOS)
        rd = Image.new('RGBA', (n, n), (0, 0, 0, 0))
        rd.paste(im, (0, 0), m)
        rd.save(f'{res}/mipmap-{d}/ic_launcher_round.png')
        a = adapt[d]
        fg.resize((a, a), Image.LANCZOS).save(f'{res}/mipmap-{d}/larp_fg.png')
    os.makedirs(f'{res}/mipmap-anydpi-v26', exist_ok=True)
    xml = '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/larp_icon_bg"/>
    <foreground android:drawable="@mipmap/larp_fg"/>
</adaptive-icon>
'''
    open(f'{res}/mipmap-anydpi-v26/ic_launcher.xml', 'w').write(xml)
    open(f'{res}/mipmap-anydpi-v26/ic_launcher_round.xml', 'w').write(xml)
    open(f'{res}/values/larp_icon.xml', 'w').write('<?xml version="1.0" encoding="utf-8"?>\n<resources><color name="larp_icon_bg">#000000</color></resources>\n')
    print('icons ok')
except Exception as e:
    print('icon step skipped:', e)
