"""Runs the headless match test (RoundTest) without downloads: python src/gametest/run.py  (from the mod folder)
Gradle's own gameTestServer task needs files that are not in the offline cache, so the server is started from the run
template inside the cached userdev jar. Mods: run/mods, gun packs: run/tacz, datapacks: run/world/datapacks."""
import glob, io, json, os, re, shutil, subprocess, sys, time, zipfile
root = os.getcwd(); env = dict(os.environ)
env.setdefault('JAVA_HOME', os.path.expandvars(r'%APPDATA%\PrismLauncher\java\java-runtime-delta'))
r = subprocess.run([os.path.join(root, 'gradlew.bat'), 'classes', 'gametestClasses', 'writeClasspath', '--offline', '-q', '--no-configuration-cache'], env=env, capture_output=True, text=True, errors='replace')
if r.returncode: sys.exit(r.stdout + r.stderr)
cp = open('build/cp.txt').read().split('\n')
userdev = glob.glob(os.path.expanduser('~/.gradle/caches/modules-2/files-2.1/net.neoforged/neoforge/*/*/*userdev.jar'))[0]
cfg = json.loads(zipfile.ZipFile(userdev).read('config.json')); client = 'client' in sys.argv; run = cfg['runs']['client' if client else 'gameTestServer']; home = 'run-client' if client else 'run'
def jar(coord):
    g, a, v = coord.split(':')[:3]
    return next(iter(glob.glob(os.path.expanduser(f'~/.gradle/caches/modules-2/files-2.1/{g}/{a}/{v}/*/{a}-{v}.jar'))), None) or sys.exit('missing ' + coord)
modules = [jar(m) for m in cfg['modules']]
names = {os.path.basename(p) for p in cp}
cp += [j for j in map(jar, (l for l in cfg['libraries'] if l.count(':') == 2 and 'listenablefuture' not in l)) if os.path.basename(j) not in names]
cp += [os.path.abspath(p) for p in glob.glob('build/moddev/artifacts/*.jar') if re.search(r'client-extra|neoforge-[\d.]+\.jar$', p) and os.path.basename(p) not in names]
os.makedirs('run', exist_ok=True); lcp = os.path.abspath('build/legacycp.txt'); open(lcp, 'w').write('\n'.join(cp))
src = [f'mcvfog%%{os.path.abspath(p)}' for p in ('build/classes/java/main', 'build/resources/main', 'build/classes/java/gametest', 'build/resources/gametest')]
env['MOD_CLASSES'] = os.pathsep.join(src)
if client and ('world' in sys.argv or 'worldlight' in sys.argv or 'worldcheck' in sys.argv): open(f'{home}/options.txt', 'w').write('onboardAccessibility:false\nskipMultiplayerWarning:true\nsoundCategory_master:0.0\ntutorialStep:none\npauseOnLostFocus:false\nguiScale:2\nrenderDistance:16\n')  # prepared by make_world.py
elif client:  # world and mods of the last server run; pictures land in run-client/screenshots
    for d in ('mods', 'tacz'): os.path.isdir(f'{home}/{d}') or shutil.copytree(f'run/{d}', f'{home}/{d}')
    shutil.copytree('run/world', f'{home}/saves/test', dirs_exist_ok=True, ignore=shutil.ignore_patterns('session.lock', 'playerdata', 'entities', 'region', 'data'))
    shutil.copytree('run/world/datapacks', f'{home}/saves/test/datapacks', dirs_exist_ok=True)
    os.makedirs(f'{home}/config', exist_ok=True)
    open(f'{home}/options.txt', 'w').write('onboardAccessibility:false\nskipMultiplayerWarning:true\nsoundCategory_master:0.0\ntutorialStep:none\npauseOnLostFocus:false\nguiScale:2\nrenderDistance:' + ('12' if 'views' in sys.argv else '6') + '\n')
else:
    for d in ('region', 'entities', 'data', 'playerdata', 'level.dat'):
        p = os.path.join('run/world', d); shutil.rmtree(p) if os.path.isdir(p) else os.path.exists(p) and os.remove(p)
props = {**run['props'], 'legacyClassPath.file': lcp, 'neoforge.enabledGameTestNamespaces': 'mcvfog', 'mcvfog.shots': str(client).lower(), 'mcvfog.lobby': str('lobby' in sys.argv).lower(), 'mcvfog.world': 'build' if 'world' in sys.argv else 'light' if 'worldlight' in sys.argv else 'check' if 'worldcheck' in sys.argv else '', 'mcvfog.map': str('map' in sys.argv or 'light' in sys.argv or 'views' in sys.argv).lower(), 'mcvfog.light': str('light' in sys.argv or 'views' in sys.argv).lower(), 'mcvfog.views': str('views' in sys.argv).lower()}
cmd = [env['JAVA_HOME'] + '/bin/java.exe', '-Xmx8G' if 'world' in sys.argv or 'worldlight' in sys.argv else '-Xmx3G', *[a.replace('{modules}', os.pathsep.join(modules)) for a in run['jvmArgs']],
       *[f'-D{k}={v}' for k, v in props.items()], '-cp', os.pathsep.join(cp), run['main'], *[a.replace('{asset_index}', '17').replace('{assets_root}', os.path.expandvars(r'%APPDATA%\PrismLauncher\assets')) for a in run['args']],
       *(['--quickPlaySingleplayer', 'test', '--width', '1280', '--height', '720', '--username', 'Dev', '--accessToken', '0'] if client else ['--nogui'])]
argfile = os.path.abspath('build/run.args'); open(argfile, 'w').write('\n'.join('"' + c.replace('\\', '/') + '"' for c in cmd[1:]))
log = open('build/gametest.log', 'w', encoding='utf-8')
p = subprocess.Popen([cmd[0], '@' + argfile], cwd=home, env=env, stdout=log, stderr=subprocess.STDOUT)
def second_screen():  # test windows belong on the second screen, without taking the focus
    import ctypes, ctypes.wintypes as w
    u = ctypes.windll.user32; left = u.GetSystemMetrics(76)
    @ctypes.WINFUNCTYPE(ctypes.c_bool, w.HWND, w.LPARAM)
    def each(h, _):
        pid = w.DWORD(); u.GetWindowThreadProcessId(h, ctypes.byref(pid)); r = w.RECT(); u.GetWindowRect(h, ctypes.byref(r))
        if pid.value == p.pid and u.IsWindowVisible(h) and r.left >= 0 and left < 0: u.SetWindowPos(h, 0, left + 60, 60, 0, 0, 0x15)
        return True
    u.EnumWindows(each, 0)
start = time.time()
while p.poll() is None:
    if client: second_screen()
    if time.time() - start > (240 if "worldcheck" in sys.argv else 480): p.kill()
    time.sleep(0.1)
for l in open('build/gametest.log', encoding='utf-8', errors='replace'):
    if re.search(r'CHECK|SHOTS|SLOTS|ARMOR ct|DUMMY|SCORE|Failed to load function|Whilst parsing|tests (passed|failed)|Couldn.t parse|MixinApply|FATAL', l): print(l.rstrip()[:420])
print('exit', p.returncode, '- full log: build/gametest.log')
