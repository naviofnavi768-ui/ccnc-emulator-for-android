"""Stand-ins for the vehicle programs that the reference project's scripts start.

Every program is this file under another name. They implement just enough of the
D-Bus names, sockets and log lines for the unmodified start-up scripts to complete,
and draw a plainly labelled test screen instead of the vehicle's.
"""
import json
import os
import socket
import sys
import time

NAME = sys.argv[1]
LOG_SOCKET = "/tmp/ccos/mock-dlt.sock"
WINDOWS = {"homehmi": "HOME", "mediahomehmi": "MEDIA", "phonehmi": "PHONE", "audiohmi": "AUDIO", "setuphmi": "SETTINGS"}


def log(message):
    """What a real program would send to the DLT log daemon."""
    line = ("mock %s: %s\n" % (NAME, message)).encode()
    for _ in range(100):
        try:
            with socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM) as connection:
                connection.sendto(line, LOG_SOCKET)
            return
        except OSError:
            time.sleep(0.1)


def console(message):
    with open("/dev/ttyAMA0", "w") as stream:
        stream.write(message + "\n")


def log_daemon():
    os.makedirs(os.path.dirname(LOG_SOCKET), exist_ok=True)
    server = socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM)
    server.bind(LOG_SOCKET)
    while True:
        sys.stdout.write(server.recv(65536).decode())
        sys.stdout.flush()


def serve(system=False, **interfaces):
    """Publish methods: interfaces maps bus names to {method: (in, out, function)}."""
    from gi.repository import Gio, GLib
    bus = Gio.bus_get_sync(Gio.BusType.SYSTEM if system else Gio.BusType.SESSION, None)
    for key, (name, path, interface, methods) in interfaces.items():
        def arguments(types, direction):
            return "".join('<arg type="%s" direction="%s"/>' % (t, direction) for t in types)
        xml = "".join('<method name="%s">%s%s</method>' % (m, arguments(i, "in"), arguments(o, "out"))
                      for m, (i, o, _) in methods.items())
        node = Gio.DBusNodeInfo.new_for_xml('<node><interface name="%s">%s</interface></node>' % (interface, xml))

        def call(connection, sender, object_path, interface_name, member, parameters, invocation, methods=methods):
            _, outputs, function = methods[member]
            result = function(*parameters.unpack())
            invocation.return_value(GLib.Variant("(%s)" % "".join(outputs), result) if outputs else None)

        bus.register_object(path, node.interfaces[0], call, None, None)
        bus.call_sync("org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus", "RequestName",
                      GLib.Variant("(su)", (name, 4)), None, Gio.DBusCallFlags.NONE, 5000, None)
    return bus, GLib


def node_state_manager():
    path = "/org/genivi/NodeStateManager/Consumer"
    session = (["s", "s", "i", "i"], ["i"], lambda *_: (1,))
    _, glib = serve(system=True, consumer=("org.genivi.NodeStateManager", path, "org.genivi.NodeStateManager.Consumer",
                                           {"RegisterSession": session, "SetSessionState": session}))
    glib.MainLoop().run()


def app_service():
    def launch(text):
        intent = json.loads(text)
        bus.emit_signal(None, "/mock", "org.ccnc.Mock", "Show", glib.Variant("(s)", (intent["targetAppId"],)))
        return (0,)
    bus, glib = serve(app=("ccos.service.AppService", "/ccos/service/AppService", "ccos.service.AppService",
                           {"LaunchApp": (["s"], ["i"], launch)}))
    glib.MainLoop().run()


def user_service():
    _, glib = serve(user=("ccos.account.user.HUserProfile", "/ccos/account/user/HUserProfile",
                          "ccos.account.user.HUserProfile", {"setActiveUser": (["s"], ["i"], lambda _: (0,))}))
    glib.MainLoop().run()


def system_service():
    language = [51]  # "not set", as on a first start

    def set_language(value):
        language[0] = value
        bus.emit_signal(None, "/ccos/system/HSystem", "ccos.system.HSystem", "onLanguageChanged",
                        glib.Variant("(i)", (value,)))
        return (0,)
    bus, glib = serve(system_=("ccos.system.HSystem", "/ccos/system/HSystem", "ccos.system.HSystem", {
        "setEventListener": (["b"], [], lambda _: None),
        "getLanguageType": ([], ["i", "i"], lambda: (language[0], 0 if language[0] < 51 else 1)),
        "setLanguageType": (["i"], ["i"], set_language)}))
    glib.MainLoop().run()


def variant_service():
    with open("/etc/sw_feature/sw_feature.json") as stream:
        brand = json.load(stream)["SW.CAR_BRAND"]["elected"]
    with open("/tmp/ccos/sw_feature.json", "w") as stream:
        json.dump({"SW.CAR_BRAND": brand}, stream)
    wait()


def answer_ping(name, path):
    _, glib = serve(ping=(name, path, name, {}))
    glib.MainLoop().run()


def listen(path):
    server = socket.socket(socket.AF_UNIX)
    server.bind(path)
    server.listen(1)
    wait()


def wait():
    while True:
        time.sleep(3600)


def status_bar():
    """The real status bar sends its Back and Menu keys through a virtual keyboard."""
    import fcntl
    import struct
    device = os.open("/dev/uinput", os.O_WRONLY)
    fcntl.ioctl(device, 0x40045564, 1)    # UI_SET_EVBIT, EV_KEY
    fcntl.ioctl(device, 0x40045565, 158)  # UI_SET_KEYBIT, KEY_BACK
    fcntl.ioctl(device, 0x405C5503, struct.pack("HHHH80sI", 3, 1, 1, 1, b"statusbarhmi device", 0))  # UI_DEV_SETUP
    fcntl.ioctl(device, 0x5501)           # UI_DEV_CREATE
    log("CHANGED : %s - state: RUN" % NAME)
    wait()


def input_router():
    import glob
    while True:
        for path in glob.glob("/sys/class/input/event*/device/name"):
            if open(path).read().strip() == "statusbarhmi device":
                log("WIR-mock: device is added (statusbarhmi device)")
                wait()
        time.sleep(0.2)


def application():
    if NAME not in WINDOWS:
        log("CHANGED : %s - state: RUN" % NAME)
        wait()
    os.environ["QT_IVI_SURFACE_ID"] = str(1000 + sorted(WINDOWS).index(NAME))
    from PyQt5.QtCore import QObject, QTimer, QUrl, pyqtSlot
    from PyQt5.QtGui import QGuiApplication
    from PyQt5.QtQuick import QQuickView
    from gi.repository import Gio

    class Bridge(QObject):
        @pyqtSlot(str)
        def touched(self, what):
            console("CCNC_MOCK_TOUCH: %s %s" % (NAME, what))

    app = QGuiApplication([NAME])
    bridge = Bridge()
    view = QQuickView()
    view.rootContext().setContextProperty("screenName", WINDOWS[NAME])
    try:
        brand = json.load(open("/tmp/ccos/sw_feature.json"))["SW.CAR_BRAND"]
    except OSError:
        brand = "?"
    view.rootContext().setContextProperty("brand", brand)
    view.rootContext().setContextProperty("bridge", bridge)
    view.setSource(QUrl.fromLocalFile("/ccos/mock/screen.qml"))
    view.setResizeMode(QQuickView.SizeRootObjectToView)
    frames = [0, time.monotonic()]

    def swapped():
        frames[0] += 1
        if frames[0] == 1:
            console("CCNC_MOCK_SHOWN: " + NAME)
            if NAME == "homehmi":
                log("HomeFrontWindow: onVisible()")
        if frames[0] % 50 == 0:
            now = time.monotonic()
            console("CCNC_MOCK_FPS: %s %.1f" % (NAME, 50 / (now - frames[1])))
            frames[1] = now

    view.frameSwapped.connect(swapped)

    def show(connection, sender, path, interface, signal, parameters):
        target, = parameters.unpack()
        if target == NAME:
            view.hide()
            frames[:] = [0, time.monotonic()]
            view.resize(1920, 720)
            view.show()
        elif view.isVisible() and target in WINDOWS:
            view.hide()

    bus = Gio.bus_get_sync(Gio.BusType.SESSION, None)
    bus.signal_subscribe(None, "org.ccnc.Mock", "Show", "/mock", None, Gio.DBusSignalFlags.NONE, show)
    QTimer.singleShot(0, lambda: log("CHANGED : %s - state: RUN" % NAME))
    app.exec_()


PROGRAMS = {
    "dlt-daemon": log_daemon,
    "NodeStateManager": node_state_manager,
    "appservice": app_service,
    "userservice": user_service,
    "systemservice": system_service,
    "variantservice": variant_service,
    "routingmanagerd": lambda: listen("/tmp/ccos/vsomeip-0"),
    "audioservice": lambda: listen("/tmp/ccos.audio.settings"),
    "updateservice": lambda: answer_ping("com.mobis.swupdate", "/com/mobis/swupdate"),
    "setupmanager": lambda: answer_ping("ccos.sys.setupmanager.SetupSystem", "/ccos/sys/setupmanager/SetupSystem"),
    "appeventmanager": lambda: answer_ping("ccos.sys.appeventmanager.AppLayerController",
                                           "/ccos/sys/appeventmanager/AppLayerController"),
    "statusbarhmi": status_bar,
    "window-input-router": input_router,
}

if NAME in PROGRAMS:
    PROGRAMS[NAME]()
elif NAME.endswith("hmi") or NAME == "popupmanager":
    application()
else:
    wait()
