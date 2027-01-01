// Fixed screenshot scenario for the Upstack Marketplace images. capture.sh copies it to the
// sandbox IDE's startup scripts, which run it once when the demo project opens. It paints IDE
// windows to PNG under build/marketplace/shots/raw and reads nothing from outside.
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.notification.Notification
import com.intellij.notification.NotificationsManager
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager

import javax.imageio.ImageIO
import javax.swing.*
import java.awt.*
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage

final String ROOT = "@@ROOT@@"
final String W = "$ROOT/build/marketplace"
final String P = "$W/storefront"
final String TOOLS = "$ROOT/docs/marketplace/tools"
final File OUT = new File("$W/shots/raw")
OUT.mkdirs()
final File LOG = new File("$W/shots/capture.log")
LOG.text = ""
final File GEOM = new File("$W/shots/geometry.txt")
GEOM.text = ""
final File SCENE = new File("$W/state/scenario")
SCENE.text = "default"
final String ONLY = new File("$W/state/only").exists() ? new File("$W/state/only").text.trim() : ""

def project = IDE.project
def app = ApplicationManager.application
def CL = PluginManagerCore.plugins.find { it.name == "Upstack" }.pluginClassLoader

def say = { String m -> LOG << "${java.time.LocalTime.now()} $m\n" }
def edt = { Closure c -> def r = null; app.invokeAndWait({ r = c() } as Runnable, ModalityState.any()); r }
def later = { Closure c -> app.invokeLater({ c() } as Runnable, ModalityState.any()) }
def pause = { long ms -> Thread.sleep(ms) }
def cls = { String n -> CL.loadClass(n) }

def field = { Object obj, String name ->
    def c = obj.getClass()
    while (c != null) {
        try { def f = c.getDeclaredField(name); f.accessible = true; return f.get(obj) }
        catch (NoSuchFieldException ignored) { c = c.superclass }
    }
    throw new NoSuchFieldException(name)
}

def walk
walk = { Component c, java.util.List acc -> acc << c; if (c instanceof Container) c.components.each { walk(it, acc) }; acc }
def all = { Component root -> walk(root, []) }
def textOf = { Component c -> (c.metaClass.respondsTo(c, "getText") ? c.text : null)?.toString() }
def ancestorNamed = { Component c, String part ->
    def p = c
    while (p != null && !p.getClass().name.contains(part)) p = p.parent
    p
}

// ------------------------------------------------------------------ painting

final double SCALE = 2d

def isOwnedBy = { Window w, Window owner ->
    def o = w.owner
    while (o != null) { if (o == owner) return true; o = o.owner }
    false
}

def shadow = { Graphics2D g, int x, int y, int w, int h ->
    def g2 = (Graphics2D) g.create()
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    for (int i = 10; i >= 1; i--) {
        g2.color = new Color(0, 0, 0, 7)
        g2.fill(new RoundRectangle2D.Double(x - i, y - i + 4, w + 2 * i, h + 2 * i, 14 + 2 * i, 14 + 2 * i))
    }
    g2.dispose()
}

def paintComponent = { Graphics2D g, JComponent c ->
    def rm = RepaintManager.currentManager(c)
    def was = rm.doubleBufferingEnabled
    rm.doubleBufferingEnabled = false
    try { c.paint(g) } finally { rm.doubleBufferingEnabled = was }
}

/** Paints [w] (its root pane) and the popups it owns, in root-pane coordinates. */
def shot = { String name, Window w ->
    edt {
        JComponent root = (w instanceof RootPaneContainer) ? ((RootPaneContainer) w).rootPane : (JComponent) w
        Rectangle area = new Rectangle(0, 0, root.width, root.height)
        def origin = root.locationOnScreen
        def owned = Window.windows.findAll { it.isShowing() && it != w && isOwnedBy(it, w) && !(it instanceof Dialog) }
        if (w instanceof Dialog) {
            owned.each { Window p ->
                def l = p.locationOnScreen
                area = area.union(new Rectangle(((int) l.x) - ((int) origin.x) - 24, ((int) l.y) - ((int) origin.y) - 24, p.width + 48, p.height + 48))
            }
        }
        def img = new BufferedImage((int) Math.ceil(area.width * SCALE), (int) Math.ceil(area.height * SCALE), BufferedImage.TYPE_INT_ARGB)
        def g = img.createGraphics()
        g.scale(SCALE, SCALE)
        g.translate(-area.x, -area.y)
        paintComponent(g, root)
        owned.each { Window p ->
            JComponent pr = (p instanceof RootPaneContainer) ? ((RootPaneContainer) p).rootPane : null
            if (pr == null || pr.width < 4 || pr.height < 4) return
            p.validate()
            def loc = pr.locationOnScreen
            int x = loc.x - origin.x, y = loc.y - origin.y
            shadow(g, x, y, pr.width, pr.height)
            def g2 = (Graphics2D) g.create()
            g2.translate(x, y)
            g2.clip(new RoundRectangle2D.Double(0, 0, pr.width, pr.height, 12, 12))
            paintComponent(g2, pr)
            g2.dispose()
            say("  + popup ${p.getClass().simpleName} at $x,$y ${pr.width}x${pr.height}")
        }
        g.dispose()
        ImageIO.write(img, "png", new File(OUT, name + ".png"))
        say("shot $name ${img.width}x${img.height} origin ${area.x},${area.y}")
    }
}

def rectIn = { Component c, JComponent root -> SwingUtilities.convertRectangle(c.parent, c.bounds, root) }
def geom = { String name, Rectangle r -> GEOM << "$name ${r.x} ${r.y} ${r.width} ${r.height}\n" }
def step = { String name, Closure body ->
    if (ONLY && !ONLY.split(",").any { name.contains(it) } && name != "layout") { say("- skip $name"); return }
    try { say("> $name"); body() } catch (Throwable t) {
        def root = t; while (root.cause != null && root.cause != root) root = root.cause
        def where = root.stackTrace.findAll { it.className.startsWith("Script") }.take(3).collect { "line ${it.lineNumber}" }.join(", ")
        say("! $name failed: $root ($where)")
    }
}

// ------------------------------------------------------------------ scenario

Thread.start("upstack-shots") {
    try {
        say("waiting for smart mode")
        DumbService.getInstance(project).waitForSmartMode()
        pause(4000)

        def frame = edt { WindowManager.getInstance().getFrame(project) }
        def twm = ToolWindowManager.getInstance(project)
        def tw = edt { twm.getToolWindow("Upstack") }
        def fem = FileEditorManager.getInstance(project)
        def service = project.getService(cls("com.upstack.stack.StackService"))
        def settings = app.getService(cls("com.upstack.settings.UpstackSettings"))
        def flows = cls("com.upstack.actions.StackFlows").getField("INSTANCE").get(null)

        def stateName = { edt { service.state.value.getClass().simpleName } }
        def loaded = { ->
            def s = service.state.value
            s.getClass().simpleName == "Loaded" && !s.detailsLoading
        }
        def waitLoaded = { String why ->
            for (int i = 0; i < 60 && !loaded(); i++) pause(500)
            say("state for $why: ${stateName()} ${loaded() ? '' : '(not loaded)'}")
            pause(1200)
        }
        def refresh = { String why ->
            def grm = cls("git4idea.repo.GitRepositoryManager").getMethod("getInstance", com.intellij.openapi.project.Project).invoke(null, project)
            def repo = edt { grm.repositories[0] }
            com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, true, true, repo.root)
            def before = service.state.value
            repo.update()
            service.requestRefresh()
            // A refresh always publishes a new state: wait for it, not for the one already there.
            for (int i = 0; i < 40 && service.state.value.is(before); i++) pause(250)
            pause(500)
            waitLoaded(why)
        }
        def scene = { String name ->
            SCENE.text = name
            refresh("scene $name")
        }
        def git = { String... args ->
            def proc = new ProcessBuilder(["git"] + args.toList()).directory(new File(P)).redirectErrorStream(true).start()
            def out = proc.inputStream.text
            proc.waitFor()
            say("git ${args.join(' ')} -> ${proc.exitValue()} ${out.trim().take(200)}")
        }
        def panel = { edt { all(tw.component).find { it.getClass().name == "com.upstack.ui.StackPanel" } } }
        def list = { edt { field(panel(), "list") } }
        def rowIndex = { String branch ->
            edt {
                def l = list()
                (0..<l.model.size).find { i ->
                    def row = l.model.getElementAt(i)
                    row.getClass().simpleName == "Layer" && row.layer.branch == branch
                }
            }
        }
        def select = { String branch -> edt { list().selectedIndex = rowIndex(branch) ?: -1 } }
        def toolRect = { edt { rectIn(ancestorNamed(tw.component, "InternalDecorator") ?: tw.component, frame.rootPane) } }
        def dumpTree = { String label, Component root ->
            edt {
                def lines = all(root).findAll { it.showing && it.width > 0 }.collect { c ->
                    def t = textOf(c)
                    "${c.getClass().name}${t ? ' "' + t.take(80) + '"' : ''} ${c.width}x${c.height}"
                }
                say("tree $label:\n  " + lines.join("\n  "))
            }
        }
        def windows = { edt { Window.windows.findAll { it.showing }.collect { w -> "${w.getClass().simpleName}${(w instanceof Dialog) ? ' "' + w.title + '"' : ''}@${w.bounds.x},${w.bounds.y} ${w.width}x${w.height}" } } }
        def openFile = { String rel, int line ->
            def vf = LocalFileSystem.instance.refreshAndFindFileByPath("$P/$rel")
            edt { fem.openTextEditor(new OpenFileDescriptor(project, vf, line, 0), true) }
        }
        def cleanEditor = {
            edt {
                def editor = fem.selectedTextEditor
                if (editor == null) return
                editor.scrollingModel.disableAnimation()
                editor.scrollingModel.scrollVertically(0)
                editor.settings.caretRowShown = false
                editor.settings.showIntentionBulb = false
                try { editor.markupModel.setTrafficLightIconVisible(false) } catch (Throwable t) { say("traffic light: $t") }
            }
        }
        def expireNotifications = {
            edt { NotificationsManager.notificationsManager.getNotificationsOfType(Notification, project).each { it.expire() } }
        }
        def dialogTitled = { String part ->
            def d = null
            for (int i = 0; i < 40 && d == null; i++) {
                d = edt { Window.windows.find { it instanceof JDialog && it.showing && it.title?.contains(part) } }
                if (d == null) pause(500)
            }
            say("dialog '$part': ${d != null}; windows ${windows()}")
            d
        }
        // The branch fields are editors with completion, not JTextField.
        def branchField = { Component d -> edt { all(d).find { it.getClass().name.endsWith("TextFieldWithCompletion") && it.showing } } }
        def setBranches = { Component d, String text ->
            def f = branchField(d)
            say("branch field: ${f?.getClass()?.simpleName}")
            edt { f?.text = text }
        }
        def closeDialog = { Window d ->
            if (d == null) return
            edt {
                def wrapper = DialogWrapper.findInstance(((JDialog) d).contentPane)
                if (wrapper != null) wrapper.close(DialogWrapper.CANCEL_EXIT_CODE) else d.dispose()
            }
            pause(1000)
        }
        def post = { AWTEvent e -> Toolkit.defaultToolkit.systemEventQueue.postEvent(e) }
        def press = { Component c, int x, int y, int button, boolean popup, int clicks = 1 ->
            def now = System.currentTimeMillis()
            int mods = button == MouseEvent.BUTTON3 ? java.awt.event.InputEvent.BUTTON3_DOWN_MASK : java.awt.event.InputEvent.BUTTON1_DOWN_MASK
            post(new MouseEvent(c, MouseEvent.MOUSE_MOVED, now, 0, x, y, 0, false))
            post(new MouseEvent(c, MouseEvent.MOUSE_PRESSED, now, mods, x, y, clicks, popup, button))
            post(new MouseEvent(c, MouseEvent.MOUSE_RELEASED, now, 0, x, y, clicks, false, button))
            if (!popup) post(new MouseEvent(c, MouseEvent.MOUSE_CLICKED, now, 0, x, y, clicks, false, button))
        }
        def hover = { Component c, int x, int y ->
            def now = System.currentTimeMillis()
            post(new MouseEvent(c, MouseEvent.MOUSE_ENTERED, now, 0, x, y, 0, false))
            post(new MouseEvent(c, MouseEvent.MOUSE_MOVED, now, 0, x, y, 0, false))
            post(new MouseEvent(c, MouseEvent.MOUSE_MOVED, now + 20, 0, x + 1, y, 0, false))
        }
        // The list popup that is showing, and the JList inside it.
        def popupList = {
            edt {
                def lists = Window.windows.findAll { it.showing && !(it instanceof Dialog) && it != frame }
                    .collectMany { w -> all(w).findAll { it instanceof JList && it.showing } }
                lists ? lists.last() : null
            }
        }
        def itemIndex = { JList pl, String prefix ->
            edt {
                (0..<pl.model.size).find { i ->
                    def v = pl.model.getElementAt(i)
                    def t = v.metaClass.respondsTo(v, "getText") ? v.text : v.toString()
                    t?.toString()?.startsWith(prefix)
                }
            }
        }
        def rightClick = { String branch ->
            def l = list()
            def r = edt { l.getCellBounds(rowIndex(branch), rowIndex(branch)) }
            edt { press(l, (int) (r.x + r.width - 280), (int) r.y + 10, MouseEvent.BUTTON3, true) }
            pause(1500)
            popupList()
        }
        def toolbarButton = { String actionId ->
            edt {
                def target = ActionManager.instance.getAction(actionId)
                all(tw.component).find { it.getClass().simpleName.contains("ActionButton") && it.showing && it.action == target }
            }
        }
        def closePopups = {
            edt {
                MenuSelectionManager.defaultManager().clearSelectedPath()
                Window.windows.findAll { it.showing && !(it instanceof Dialog) && it != frame && it.getClass().simpleName == "HeavyWeightWindow" }.each { w ->
                    def popup = all(w).collect { com.intellij.openapi.ui.popup.util.PopupUtil.getPopupContainerFor(it) }.find { it != null }
                    if (popup != null) popup.cancel() else w.visible = false
                }
                com.intellij.ide.IdeTooltipManager.instance.hideCurrentNow(false)
            }
            pause(800)
        }

        def mainLayout = {
            edt {
                twm.toolWindowIds.each { id -> if (id != "Upstack") twm.getToolWindow(id)?.hide() }
                frame.setSize(1280, 700)
                def screen = frame.graphicsConfiguration.bounds
                frame.setLocation((int) (screen.x + screen.width - 1280), (int) screen.y + 60)
                tw.show()
            }
            pause(600)
            edt { tw.stretchWidth(560 - (ancestorNamed(tw.component, "InternalDecorator") ?: tw.component).width) }
            pause(600)
        }

        def method = { Object o, String name -> def theirs = (o.getClass().methods + o.getClass().declaredMethods).toList(); def m = theirs.find { it.name == name } ?: theirs.find { it.name.startsWith(name) }; m.accessible = true; m }
        def fn = java.lang.reflect.Proxy.newProxyInstance(CL, [cls("kotlin.jvm.functions.Function0")] as Class[], { p, m, a -> null } as java.lang.reflect.InvocationHandler)
        def targetOf = { Object pr ->
            def targets = cls("com.upstack.actions.PrTarget").getField("Companion").get(null)
            method(targets, "fromPullRequest").invoke(targets, pr)
        }
        def cards = { edt { all(tw.component).find { it.getClass().name == "com.upstack.ui.PullRequestList" && it.showing } } }
        def setIcons = { p ->
            // Initials, not the pictures of whoever has these logins on GitHub: set before anything asks for one.
            def icons = field(field(field(p, "writes"), "avatars"), "icons")
            def make = cls("com.upstack.ui.AvatarIcon").declaredConstructors.find { it.parameterCount == 4 }
            make.accessible = true
            ["sam-rivera", "noa-lin", "teo-marsh"].each { icons[it] = make.newInstance(it, null, 20, fn) }
        }
        // The *Pull Requests* tab, once its cards are there.
        def showCards = {
            def cm = tw.contentManager
            edt { cm.setSelectedContent(cm.contents.find { it.displayName == "Pull Requests" }) }
            for (int i = 0; i < 40 && !(edt { cards()?.model?.size }); i++) pause(500)
            cards()
        }
        def showStack = {
            def cm = tw.contentManager
            edt { cm.setSelectedContent(cm.contents.find { it.displayName == "Stack" }) }
            pause(1000)
        }

        step("layout") {
            edt {
                settings.ghPath = "$TOOLS/gh"
                all(frame.rootPane).findAll { c ->
                    def t = textOf(c) ?: c.accessibleContext?.accessibleName
                    t != null && t.toString().contains("Unlock Ultimate")
                }.each { c -> c.visible = false }
                frame.extendedState = Frame.NORMAL
                frame.setSize(1280, 700)
                def screen = frame.graphicsConfiguration.bounds
                frame.setLocation((int) (screen.x + screen.width - 1280), (int) screen.y + 60)
                say("screen $screen, frame ${frame.bounds}")
                twm.toolWindowIds.each { id -> if (id != "Upstack") twm.getToolWindow(id)?.hide() }
                fem.openFiles.each { fem.closeFile(it) }
                try { com.intellij.codeInsight.codeVision.settings.CodeVisionSettings.getInstance().codeVisionEnabled = false } catch (Throwable t) { say("codevision: $t") }
                try { com.intellij.codeInsight.hints.InlayHintsSettings.instance().setEnabledGlobally(false) } catch (Throwable t) { say("inlay: $t") }
                try { com.intellij.openapi.editor.ex.EditorSettingsExternalizable.getInstance().stickyLinesShown = false } catch (Throwable t) { say("sticky: $t") }
                try {
                    def ui = com.intellij.ide.ui.UISettings.getInstance()
                    ui.showNavigationBar = false
                    ui.fireUISettingsChanged()
                } catch (Throwable t) { say("navbar: $t") }
            }
            service.requestRefresh()
            pause(800)
            edt { tw.show() }
            pause(800)
            edt { tw.stretchWidth(560 - (ancestorNamed(tw.component, "InternalDecorator") ?: tw.component).width) }
            openFile("src/api/refunds.ts", 13)
            pause(2500)
            cleanEditor()
            waitLoaded("layout")
            expireNotifications()
            pause(800)
            geom("frame", edt { new Rectangle(0, 0, frame.rootPane.width, frame.rootPane.height) })
            geom("toolwindow", toolRect())
            geom("statusbar", edt { rectIn(WindowManager.getInstance().getStatusBar(project).component, frame.rootPane) })
        }

        step("hero") {
            select("refunds/partial-refunds-api")
            pause(800)
            shot("01-hero", frame)
        }

        step("glance") {
            scene("glance")
            select("refunds/partial-refunds-api")
            pause(600)
            shot("02-glance-plain", frame)
            def l = list()
            def r = edt { l.getCellBounds(rowIndex("refunds/refund-dialog"), rowIndex("refunds/refund-dialog")) }
            edt { hover(l, (int) r.x + 120, (int) r.y + 10) }
            pause(2500)
            shot("02-glance", frame)
            closePopups()
            scene("default")
        }

        step("layer menu") {
            def pl = rightClick("refunds/currency-conversion")
            say("layer menu: ${pl?.getClass()?.name} items ${edt { pl ? (0..<pl.model.size).collect { pl.model.getElementAt(it).text } : [] }}")
            if (pl != null) {
                def i = itemIndex(pl, "Rebase Upstack from Here")
                edt { pl.selectedIndex = i ?: 0 }
                pause(600)
                def b = edt { pl.getCellBounds(i ?: 0, i ?: 0) }
                // The real mouse over the menu takes the selection away: again until the help is up.
                for (int n = 0; n < 4; n++) {
                    edt { pl.selectedIndex = i ?: 0; hover(pl, (int) b.x + 60 + n, (int) b.y + 8) }
                    pause(2500)
                    if (edt { Window.windows.count { it.showing && it.getClass().simpleName == "HeavyWeightWindow" } } > 1 && edt { pl.selectedIndex } == i) break
                }
                say("windows with menu: ${windows()}")
                shot("03-layer-menu", frame)
                i = itemIndex(pl, "Merge Up to Here")
                edt { pl.selectedIndex = i ?: 0 }
                b = edt { pl.getCellBounds(i ?: 0, i ?: 0) }
                edt { hover(pl, (int) b.x + 60, (int) b.y + 8) }
                pause(2500)
                shot("03-layer-menu-merge", frame)
            }
            closePopups()
        }

        step("pull requests") {
            def cm = tw.contentManager
            edt { cm.setSelectedContent(cm.contents.find { it.displayName == "Pull Requests" }); tw.stretchWidth(160) }
            def prs = { edt { all(tw.component).find { it.getClass().name == "com.upstack.ui.PullRequestList" && it.showing } } }
            for (int i = 0; i < 40 && !(edt { prs()?.model?.size }); i++) pause(500)
            def l = prs()
            def row = edt { (0..<l.model.size).find { l.model.getElementAt(it).number == 482 } }
            edt { l.selectedIndex = row }
            pause(1500)
            geom("pr-window", toolRect())
            geom("pr-rows", edt { SwingUtilities.convertRectangle(l, l.getCellBounds(0, 4), frame.rootPane) })
            shot("17-pull-requests", frame)
            // The stack pill of that card, wherever its row is laid out.
            def at = edt {
                def r = l.getCellBounds(row, row)
                def hits = []
                for (int x = r.x; x < r.x + r.width; x += 2) for (int y = r.y; y < r.y + r.height; y += 2) {
                    if (l.stackAt(new Point(x, y)) != null) hits << new Point(x, y)
                }
                hits ? hits[hits.size().intdiv(2)] : null
            }
            say("stack pill at $at")
            press(l, (int) at.x, (int) at.y, MouseEvent.BUTTON1, false)
            def layers = null
            for (int i = 0; i < 40 && !layers; i++) { pause(500); def pl = popupList(); if (edt { pl?.model?.size } == 4) layers = pl }
            pause(800)
            shot("18-stack-popup", frame)
            closePopups()
            edt {
                cm.setSelectedContent(cm.contents.find { it.displayName == "Stack" })
                tw.stretchWidth(-160)
            }
            pause(1000)
        }

        step("page of a pull request") {
            def cm = tw.contentManager
            edt {
                def screen = frame.graphicsConfiguration.bounds
                frame.setSize(1280, (int) Math.min(864, screen.height - 100))
                cm.setSelectedContent(cm.contents.find { it.displayName == "Pull Requests" })
                // The page is in the editor: the tool window leaves it the room.
                tw.stretchWidth(-220)
            }
            def prs = { edt { all(tw.component).find { it.getClass().name == "com.upstack.ui.PullRequestList" && it.showing } } }
            for (int i = 0; i < 40 && !(edt { prs()?.model?.size }); i++) pause(500)
            def l = prs()
            def pr = edt { (0..<l.model.size).collect { l.model.getElementAt(it) }.find { it.number == 482 } }
            def target = targetOf(pr)
            def opener = cls("com.upstack.ui.PullRequestEditors").getField("INSTANCE").get(null)
            def page = { all(frame.rootPane).find { it.getClass().name == "com.upstack.ui.PullRequestDetailPanel" } }
            edt {
                opener.getClass().declaredMethods.find { it.name == "show" }.invoke(opener, project, pr, target, null, null)
                def p = page()
                if (p != null) setIcons(p)
            }
            def shownPage = null
            for (int i = 0; i < 40 && shownPage == null; i++) {
                shownPage = edt { page() }
                if (shownPage == null) pause(500)
            }
            if (shownPage != null && edt { field(field(field(shownPage, "writes"), "avatars"), "icons").isEmpty() }) edt { setIcons(shownPage) }
            for (int i = 0; i < 40 && shownPage != null && !(edt { field(shownPage, "page").visible }); i++) pause(500)
            pause(1000)
            say("page opens at ${edt { all(shownPage).find { it instanceof JViewport }.viewPosition.y }}")
            say("page: ${edt { field(shownPage, 'status').text }}")
            def tile = edt { all(shownPage).find { it.getClass().simpleName == "Tile" && it.part.name() == "CHECKS" } }
            edt { method(tile, "toggle").invoke(tile) }
            pause(1500)
            geom("page-window", edt { rectIn(shownPage, frame.rootPane) })
            shot("19-pull-request-page", frame)
            def slot = edt { field(shownPage, "items")["T1"] }
            edt { slot.scrollRectToVisible(new Rectangle(0, 0, slot.width, slot.height)) }
            pause(1000)
            geom("page-thread", edt { rectIn(slot, frame.rootPane) })
            shot("20-pull-request-thread", frame)
            // Its tabs: the changes, with a file of a conversation, and the conversations.
            def tabs = field(shownPage, "tabs")
            edt { tabs.selectedIndex = 1 }
            def view = { int i -> field(shownPage, "views").find { it.key.ordinal() == i }?.value }
            edt { setIcons(view(1)) }
            for (int i = 0; i < 40 && !(edt { field(view(1), "loadedFile") }); i++) pause(500)
            pause(1500)
            say("changes: ${edt { field(view(1), 'status').text }}")
            geom("page-changes", edt { rectIn(shownPage, frame.rootPane) })
            shot("26-page-changes", frame)
            // A comment that waits for the review, under its line, and the conversation opened to answer it.
            def changes = view(1)
            // What is internal has the name of the module after its own.
            def ask = { Object of, String name, Object... with ->
                def m = of.getClass().declaredMethods.find { (it.name == name || it.name.startsWith(name + '$') && !it.name.contains('lambda')) && it.parameterCount == with.length }
                m.accessible = true
                m.invoke(of, with)
            }
            def side = edt { ask(changes, "getSides")?.second }
            if (side != null) {
                def threads = edt { ask(changes, "getThreadsHere") }
                def file = edt { field(changes, "shown") }
                def line = edt { (threads ? threads[0].line : 1) + 1 }
                def text = edt { side.document.text.readLines()[line - 1] }
                edt { field(changes, "notes").add(pr.url, field(file, "file").path, true, line, line, [text], "Should the total also take the discount into account?", field(file, "head")) }
                pause(1500)
                shot("29-page-waiting", frame)
                // The window of the review stays open beside the code.
                // As who reviews it: nobody approves their own.
                def read = field(shownPage, "overview")
                def viewer = read.getClass().getDeclaredField("viewer"); viewer.accessible = true
                def me = viewer.get(read)
                edt { viewer.set(read, "noa-lin"); ask(shownPage, "submitReview") }
                def review = dialogTitled("Submit Review")
                if (review != null) {
                    edt { all(review).find { it instanceof javax.swing.text.JTextComponent && it.editable && it.showing }.text = "Nice split. One question about the total." }
                    pause(1500)
                    // The mouse of whoever takes the pictures may be over it.
                    edt {
                        com.intellij.ide.IdeTooltipManager.instance.hideCurrentNow(false)
                        Window.windows.findAll { it.showing && it.getClass().simpleName == "HeavyWeightWindow" }.each { it.visible = false }
                        shot("32-submit-review", review)
                    }
                    edt { viewer.set(read, me) }
                    closeDialog(review)
                    pause(500)
                } else say("no window of the review")
                // The conversation is in the other file: the link goes to it.
                edt { ask(changes, "nextConversation") }
                for (int i = 0; i < 40 && !(edt { ask(changes, "getThreadsHere") && ask(changes, "getSides") }); i++) pause(500)
                pause(1500)
                threads = edt { ask(changes, "getThreadsHere") }
                side = edt { ask(changes, "getSides")?.second }
                if (threads && side != null) {
                    edt {
                        def area = side.scrollingModel.visibleArea
                        def e = new java.awt.event.MouseEvent(side.contentComponent, java.awt.event.MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0, (int) area.x + 20, (int) area.y + 20, 1, false, java.awt.event.MouseEvent.BUTTON1)
                        ask(changes, "openConversation", threads[0], e)
                    }
                    pause(1500)
                    edt { ask(changes, "replyArea", threads[0].id).text = "Good catch, I will rename it." }
                    pause(800)
                    shot("30-page-conversation", frame)
                    edt { field(field(changes, "conversation"), "popup").cancel() }
                } else say("the conversation is not in the changes")
                edt { def notes = field(changes, "notes"); notes.forget(pr.url, notes.of(pr.url).collect { it.id }) }
            } else say("no two columns in the changes")
            edt { ask(shownPage, "editDescription") }
            pause(1500)
            shot("31-page-edit", frame)
            edt { def e = field(shownPage, "descriptionEditor"); all(e).find { it instanceof javax.swing.JButton && it.text == "Cancel" }.doClick() }
            edt { tabs.selectedIndex = 3; setIcons(view(3)) }
            pause(1500)
            shot("27-page-threads", frame)
            edt { tabs.selectedIndex = 2 }
            pause(2500)
            shot("28-page-checks", frame)
            edt {
                def file = fem.openFiles.find { it.name == "#482" }
                if (file != null) fem.closeFile(file)
                cm.setSelectedContent(cm.contents.find { it.displayName == "Stack" })
            }
            mainLayout()
        }

        step("issues") {
            def cm = tw.contentManager
            edt {
                def screen = frame.graphicsConfiguration.bounds
                frame.setSize(1400, (int) Math.min(864, screen.height - 100))
                // Whole on the screen: a popup that does not fit is moved away from its place.
                frame.setLocation((int) (screen.x + screen.width - 1420), (int) screen.y + 60)
                cm.setSelectedContent(cm.contents.find { it.displayName == "Issues" })
            }
            def issueCards = { edt { all(tw.component).find { it.getClass().name == "com.upstack.ui.IssueCards" && it.showing } } }
            for (int i = 0; i < 40 && !(edt { issueCards()?.model?.size }); i++) pause(500)
            def l = issueCards()
            edt { l.selectedIndex = 0 }
            pause(1000)
            geom("issues-window", toolRect())
            geom("issues-rows", edt { SwingUtilities.convertRectangle(l, l.getCellBounds(0, l.model.size - 1), frame.rootPane) })
            shot("33-issues", frame)
            // Three of them, and what can be done with all at once.
            edt { l.selectedIndices = [0, 2, 3] as int[] }
            pause(1000)
            shot("42-issues-several", frame)
            edt { l.selectedIndex = 0 }
            later { def p = ancestorNamed(l, "IssuesPanel"); method(p, "manage").invoke(p, true) }
            def labelsWindow = dialogTitled("Labels of")
            if (labelsWindow != null) {
                pause(2500)
                shot("43-labels", labelsWindow)
                closeDialog(labelsWindow)
            }
            // The same list by groups, with what can be written offered under the search; and the menu of the views.
            def issuesPanel = ancestorNamed(l, "IssuesPanel")
            def groupOf = { String name -> cls("com.upstack.stack.IssueGroup").declaredConstructors.find { it.parameterCount == 1 }.newInstance(name) }
            def lookFor = { String text, String group -> edt { method(issuesPanel, "look").invoke(issuesPanel, text, field(issuesPanel, "view"), groupOf(group)) } }
            lookFor("label:payments", "status")
            pause(2000)
            edt { method(issuesPanel, "saveAs").invoke(issuesPanel, "Payments by status") }
            lookFor("", "status")
            pause(2000)
            edt { frame.toFront(); field(issuesPanel, "input").textEditor.requestFocus() }
            pause(800)
            edt { method(issuesPanel, "write").invoke(issuesPanel, "label:") }
            pause(2500)
            say("offered: ${edt { field(field(issuesPanel, 'suggestions'), 'model').size }}")
            shot("36-issues-complete", frame)
            edt { method(field(issuesPanel, "suggestions"), "hide").invoke(field(issuesPanel, "suggestions")) }
            lookFor("label:payments", "status")
            pause(2000)
            def viewsChip = edt { field(field(issuesPanel, "filters"), "views") }
            // Another window in front closes the menu: it says so, and presses again.
            def menuOpen = { edt { Window.windows.any { it.showing && it != frame && isOwnedBy(it, frame) && !(it instanceof Dialog) } } }
            for (int i = 0; i < 4 && !menuOpen(); i++) {
                def active = edt { frame.active }
                edt { press(viewsChip, 20, 8, MouseEvent.BUTTON1, false) }
                pause(2000)
                say("views menu: ${menuOpen()}, window in front before: $active, after: ${edt { frame.active }}")
            }
            shot("37-issues-views", frame)
            closePopups()
            lookFor("", "off")
            pause(1500)
            edt { tw.stretchWidth(-220) }
            def issue = edt { l.model.getElementAt(0) }
            def links = cls("com.upstack.ui.GitHubLinks").getField("INSTANCE").get(null)
            edt { links.getClass().declaredMethods.find { it.name == "open" && it.parameterTypes[0].simpleName == "Project" }.invoke(links, project, issue.url) }
            def page = { all(frame.rootPane).find { it.getClass().name == "com.upstack.ui.IssueDetailPanel" } }
            def shownPage = null
            for (int i = 0; i < 40 && shownPage == null; i++) { shownPage = edt { page() }; if (shownPage == null) pause(500) }
            edt { setIcons(shownPage) }
            for (int i = 0; i < 40 && !(edt { field(shownPage, "page").visible }); i++) pause(500)
            pause(2500)
            // Made again with the initials: some picture may have been asked before.
            edt { def slot = field(shownPage, "sideSlot"); def was = slot.getClass().getDeclaredField("shown"); was.accessible = true; was.set(slot, null); method(shownPage, "render").invoke(shownPage) }
            pause(500)
            say("issue: ${edt { field(shownPage, 'status').text }}")
            geom("issue-page", edt { rectIn(shownPage, frame.rootPane) })
            shot("34-issue-page", frame)
            edt { field(shownPage, "tabs").selectedIndex = 1 }
            pause(1500)
            shot("39-issue-work", frame)
            def workFlows = field(shownPage, "flows")
            later { def m = workFlows.getClass().declaredMethods.find { it.name == "startWork" }; m.accessible = true; m.invoke(workFlows, field(shownPage, "target"), issue) }
            def starting = dialogTitled("Start Work on #470")
            if (starting != null) {
                pause(1500)
                shot("40-start-work", starting)
                closeDialog(starting)
            }
            later { def m = workFlows.getClass().declaredMethods.find { it.name == "stackOf" }; m.accessible = true; m.invoke(workFlows, field(shownPage, "target"), field(shownPage, "issue")) }
            def stacking = dialogTitled("Stack from #470")
            if (stacking != null) {
                pause(1500)
                shot("41-stack-of", stacking)
                closeDialog(stacking)
            }
            edt { field(shownPage, "tabs").selectedIndex = 2 }
            pause(800)
            shot("35-issue-activity", frame)
            edt { field(shownPage, "tabs").selectedIndex = 0 }
            // A new one, with its text and its properties.
            def drafts = cls("com.upstack.stack.IssueDraft").declaredConstructors.find { it.parameterCount == 7 }
            drafts.accessible = true
            def draft = drafts.newInstance("Say the rate a refund used", "Support cannot tell which rate was applied when a customer asks.\n\n- [ ] Show it in the refund dialog\n- [ ] Keep it in the audit log\n\nFollows #470.",
                ["payments"], ["sam-rivera"], null, "Feature", null)
            def news = cls("com.upstack.ui.NewIssue").getField("INSTANCE").get(null)
            def repository = edt { method(issuesPanel, "github").invoke(issuesPanel) }
            later { def m = news.getClass().declaredMethods.find { it.name == "open" && it.parameterCount == 5 }; m.accessible = true; m.invoke(news, project, repository, draft, false, null) }
            def made = dialogTitled("New Issue")
            if (made != null) {
                pause(2500)
                edt { made.setSize(760, 560); made.validate(); made.rootPane.requestFocusInWindow() }
                pause(1000)
                shot("38-new-issue", made)
                closeDialog(made)
            }
        }

        step("checks tab") {
            def cm = tw.contentManager
            edt {
                def screen = frame.graphicsConfiguration.bounds
                frame.setSize(1280, (int) Math.min(864, screen.height - 100))
                tw.stretchWidth(-220)
            }
            def l = showCards()
            def pr = edt { (0..<l.model.size).collect { l.model.getElementAt(it) }.find { it.number == 483 } }
            def target = targetOf(pr)
            def page = { all(frame.rootPane).find { it.getClass().name == "com.upstack.ui.PullRequestDetailPanel" && field(it, "pr").number == 483 } }
            edt { def prFlows = cls("com.upstack.actions.PrFlows").getField("INSTANCE").get(null); prFlows.showPage(project, target, cls("com.upstack.ui.PageTab").enumConstants.find { it.name() == "CHECKS" }, null); def p = page(); if (p != null) setIcons(p) }
            def shown = null
            for (int i = 0; i < 40 && shown == null; i++) { shown = edt { page() }; if (shown == null) pause(250) }
            if (edt { field(field(field(shown, "writes"), "avatars"), "icons").isEmpty() }) edt { setIcons(shown) }
            def view = { field(shown, "views").find { it.key.name() == "CHECKS" }?.value }
            for (int i = 0; i < 40 && !(edt { view() != null && field(view(), "checks") != null }); i++) pause(250)
            pause(4000)
            geom("checks-window", edt { rectIn(shown, frame.rootPane) })
            shot("21-checks", frame)
            // A job of a run that goes on: what it offers.
            def names = edt { field(view(), "list") }
            def at = edt { (0..<names.model.size).find { names.model.getElementAt(it).name == "deploy" } }
            say("checks: ${edt { (0..<names.model.size).collect { names.model.getElementAt(it).title } }}")
            edt { names.selectedIndex = at }
            pause(2500)
            geom("checks-detail", edt { rectIn(field(view(), "detailScroll").viewport, frame.rootPane) })
            shot("22-checks-running", frame)
            edt {
                def file = fem.openFiles.find { it.name == "#483" }
                if (file != null) fem.closeFile(file)
                cm.setSelectedContent(cm.contents.find { it.displayName == "Stack" })
            }
            mainLayout()
        }

        step("card menu") {
            edt { tw.stretchWidth(160) }
            def l = showCards()
            def row = edt { (0..<l.model.size).find { l.model.getElementAt(it).number == 482 } }
            def b = edt { l.selectedIndex = row; l.getCellBounds(row, row) }
            pause(1000)
            geom("menu-window", toolRect())
            press(l, (int) b.x + 330, (int) b.y + 20, MouseEvent.BUTTON3, true)
            pause(1500)
            def pl = popupList()
            say("card menu: ${pl == null ? null : edt { (0..<pl.model.size).collect { pl.model.getElementAt(it).text } }}")
            def i = itemIndex(pl, "Merge")
            edt { pl.selectedIndex = i }
            def ib = edt { pl.getCellBounds(i, i) }
            edt { hover(pl, (int) ib.x + 60, (int) (ib.y + ib.height - 2)) }
            pause(2500)
            edt { pl.selectedIndex = i }
            shot("23-card-menu", frame)
            edt { com.intellij.openapi.ui.popup.util.PopupUtil.getPopupContainerFor(pl).handleSelect(true) }
            def d = dialogTitled("Merge")
            if (d != null) {
                pause(1500)
                dumpTree("merge from the list", d)
                shot("24-merge-pr", d)
                closeDialog(d)
            }
            closePopups()
            showStack()
            edt { tw.stretchWidth(-160) }
        }

        step("toolbar tooltip") {
            def button = toolbarButton("Upstack.PublishDraft")
            say("publish draft button: $button")
            if (button != null) {
                edt { hover(button, 12, 12) }
                pause(3000)
                say("windows with tooltip: ${windows()}")
                shot("04-toolbar-tooltip", frame)
            }
            closePopups()
        }

        step("new stack") {
            git("checkout", "-q", "main")
            refresh("on main")
            later { flows.initStack(project, null) }
            def d = dialogTitled("New Stack")
            if (d != null) {
                setBranches(d, "search/fuzzy-matching search/typo-tolerance search/results-page")
                pause(500)
                edt { d.setSize((int) d.width + 140, (int) d.height); d.validate() }
                pause(1500)
                dumpTree("new stack", d)
                shot("05-new-stack", d)
                closeDialog(d)
            }
            git("checkout", "-q", "refunds/partial-refunds-api")
            refresh("back on the layer")
        }

        step("add layer") {
            later { flows.addLayer(project) }
            def d = dialogTitled("Add Layer")
            if (d != null) {
                def box = edt { all(d).find { it instanceof JCheckBox && it.showing } }
                setBranches(d, "refunds/refund-emails")
                edt { box?.doClick() }
                pause(500)
                def subject = edt { all(d).find { it instanceof JTextField && it.showing } }
                edt { subject?.text = "Email the customer when a refund goes through" }
                pause(500)
                edt { d.setSize(Math.max((int) d.width, 672), (int) d.height); d.validate() }
                pause(1500)
                dumpTree("add layer", d)
                shot("06-add-layer", d)
                closeDialog(d)
            }
        }

        step("publish") {
            scene("publish")
            later { flows.publishStack(project, null) }
            def d = dialogTitled("Publish Stack")
            if (d != null) {
                pause(1000)
                def texts = edt { all(d).findAll { it instanceof javax.swing.text.JTextComponent && it.showing && it.editable } }
                say("publish fields: ${texts.size()}")
                def values = ["Record every refund in an audit log",
                              "Finance reconciles refunds against this log every night. Each entry keeps who refunded, how much and why.",
                              "Refund dialog on the orders page",
                              "A Refund button on each order opens a dialog with the amount and a reason."]
                edt { texts.eachWithIndex { t, i -> if (i < values.size()) { t.text = values[i]; t.caretPosition = 0 } } }
                def ready = edt { all(d).findAll { it instanceof JCheckBox && it.showing } }
                say("publish checkboxes: ${ready.collect { it.text + '=' + it.selected }}")
                edt { if (ready.size() > 1 && !ready[1].selected) ready[1].doClick() }
                edt { d.setSize((int) d.width, 770); d.validate() }
                edt { texts.each { it.select(0, 0) }; d.rootPane.requestFocusInWindow() }
                pause(1500)
                dumpTree("publish", d)
                shot("07-publish", d)
                closeDialog(d)
            }
            scene("default")
        }

        step("labels") {
            def pl = rightClick("refunds/currency-conversion")
            def i = pl == null ? null : itemIndex(pl, "Labels")
            if (i != null) {
                edt { pl.selectedIndex = i }
                pause(300)
                edt {
                    def popup = com.intellij.openapi.ui.popup.util.PopupUtil.getPopupContainerFor(pl)
                    popup.handleSelect(true)
                }
                def d = dialogTitled("Labels")
                if (d == null) d = edt { Window.windows.find { it instanceof JDialog && it.showing } }
                if (d != null) {
                    pause(1500)
                    dumpTree("labels", d)
                    shot("08-labels", d)
                    closeDialog(d)
                }
            }
            closePopups()
        }

        step("merge") {
            later { flows.mergeStack(project, "refunds/currency-conversion") }
            def d = dialogTitled("Merge")
            if (d != null) {
                pause(1500)
                dumpTree("merge", d)
                shot("09-merge", d)
                closeDialog(d)
            }
        }

        step("close") {
            later { flows.closeStack(project) }
            def d = dialogTitled("Close Stack")
            if (d != null) {
                pause(1500)
                dumpTree("close", d)
                shot("10-close", d)
                closeDialog(d)
            }
        }

        step("layer changes") {
            def pl = rightClick("refunds/currency-conversion")
            def i = pl == null ? null : itemIndex(pl, "Show Layer Changes")
            if (i != null) {
                edt { pl.selectedIndex = i }
                pause(300)
                edt { com.intellij.openapi.ui.popup.util.PopupUtil.getPopupContainerFor(pl).handleSelect(true) }
                pause(4000)
                edt { tw.hide(); frame.setSize(1440, 780); frame.setLocation((int) (frame.graphicsConfiguration.bounds.x + frame.graphicsConfiguration.bounds.width - 1440), (int) frame.y) }
                pause(1500)
                def tree = edt { all(frame.rootPane).find { it instanceof JTree && it.showing && it.getClass().name.contains("Changes") } }
                say("changes tree: ${tree?.getClass()?.name}")
                if (tree != null) {
                    def row = edt { (0..<tree.rowCount).find { tree.getPathForRow(it).lastPathComponent.toString().contains("payment-service.ts") } }
                    say("payment-service row: $row")
                    if (row != null) {
                        edt {
                            try {
                                def ds = com.intellij.diff.impl.DiffSettingsHolder.DiffSettings.getSettings()
                                ds.diffToolsOrder = ["com.intellij.diff.tools.fragmented.UnifiedDiffTool", "com.intellij.diff.tools.simple.SimpleDiffTool"]
                            } catch (Throwable t) { say("unified: $t") }
                            // Unchanged lines folded, as in a pull request's Files changed.
                            def holder = com.intellij.diff.tools.util.base.TextDiffSettingsHolder.TextDiffSettings
                            ([holder.getSettings()] + [null, "Default", "ChangesView", "VcsLogChanges", "Commit"].collect { holder.getSettings(it) }).each {
                                it.expandByDefault = false
                                it.contextRange = 2
                            }
                            tree.selectionRow = row
                            def browser = tree.parent
                            while (browser != null && !browser.metaClass.respondsTo(browser, "getSelectedChanges")) browser = browser.parent
                            def changes = browser.selectedChanges
                            say("selected changes: ${changes.size()}")
                            com.intellij.openapi.vcs.changes.actions.diff.ShowDiffAction.showDiffForChange(project, changes)
                        }
                        pause(4000)
                    }
                }
                say("windows after diff: ${windows()}")
                geom("layer-changes-frame", edt { new Rectangle(0, 0, frame.rootPane.width, frame.rootPane.height) })
                shot("11-layer-changes", frame)
                edt { fem.openFiles.findAll { !it.name.endsWith("refunds.ts") }.each { fem.closeFile(it) } }
            }
            closePopups()
            mainLayout()
            openFile("src/api/refunds.ts", 13)
            pause(1000)
            cleanEditor()
        }

        step("needs rebase") {
            git("update-ref", "refs/heads/refunds/currency-conversion", "refs/demo/currency-fix")
            refresh("needs rebase")
            def marked = { def st = service.state.value; st.getClass().simpleName == "Loaded" && st.snapshot.layers.any { it.needsRebase } }
            for (int i = 0; i < 40 && !marked(); i++) pause(250)
            say("needs rebase marked: ${marked()}")
            waitLoaded("needs rebase, marked")
            select("refunds/currency-conversion")
            pause(1500)
            shot("12-needs-rebase-gotit", frame)
            edt {
                def tip = field(panel(), "upstackTip")
                say("upstack tip: ${tip?.getClass()?.name}")
                try { tip?.hidePopup() } catch (Throwable t) { say("hide tip: $t") }
            }
            pause(1000)
            shot("12-needs-rebase", frame)
            def button = toolbarButton("Upstack.RebaseMenu")
            say("rebase menu button: $button")
            if (button != null) {
                edt { press(button, 12, 12, MouseEvent.BUTTON1, false) }
                pause(2000)
                def pl = popupList()
                say("rebase menu: ${pl?.getClass()?.name}")
                pause(1000)
                say("windows with rebase menu: ${windows()}")
                shot("12-rebase-menu", frame)
            }
            closePopups()
        }

        step("conflicts") {
            later { flows.rebaseUpstack(project, "refunds/currency-conversion") }
            def d = null
            for (int i = 0; i < 60 && d == null; i++) {
                pause(1000)
                d = edt { Window.windows.find { it instanceof JDialog && it.showing } }
            }
            say("after rebase: ${windows()}")
            pause(2500)
            if (d != null) {
                edt { d.setSize(680, 400); d.validate() }
                pause(1500)
                dumpTree("conflicts dialog", d)
                shot("13-conflicts-dialog", d)
                closeDialog(d)
            }
            pause(2000)
            expireNotifications()
            mainLayout()
            refresh("conflicts")
            pause(3000)
            waitLoaded("conflicts, again")
            dumpTree("toolwindow in conflict", tw.component)
            shot("13-conflicts-frame", frame)
        }

        step("settings") {
            def conf = cls("com.upstack.settings.UpstackConfigurable").getConstructor(com.intellij.openapi.project.Project).newInstance(project)
            later { ShowSettingsUtil.instance.editConfigurable(project, conf) }
            def d = dialogTitled("Upstack")
            if (d != null) {
                edt { d.setSize(860, 520); d.validate() }
                pause(1500)
                def check = edt { all(d).find { it instanceof JButton && it.showing && it.text == "Check" } }
                say("check button: $check")
                edt { check?.doClick() }
                pause(6000)
                edt {
                    all(d).each { c ->
                        def t = textOf(c)
                        if (t != null && t.contains("$TOOLS/gh") && c.metaClass.respondsTo(c, "setText", String)) {
                            // The settings labels add the <html> themselves and refuse a text that has it.
                            c.text = t.replace("$TOOLS/gh", "/opt/homebrew/bin/gh").replaceAll(/(?s)<head>.*?<\/head>|<\/?(html|body)[^>]*>/, "").trim()
                        }
                    }
                    d.validate()
                }
                pause(800)
                // Down to the last section, with the row where the crop starts at the top.
                edt {
                    def content = all(d).findAll { it.getClass().simpleName == "DialogPanel" }.max { it.height }
                    def view = SwingUtilities.getAncestorOfClass(JViewport, content)
                    def first = all(content).find { textOf(it)?.startsWith("After a commit on a lower layer") }
                    int top = SwingUtilities.convertPoint(first.parent, first.location, content).y - 14
                    d.setSize(860, (int) d.height - (int) view.height + content.height - top)
                    d.validate()
                    view.viewPosition = new Point(0, content.height - view.height)
                    say("settings from $top of ${content.height}, view ${view.height}")
                }
                pause(800)
                dumpTree("settings", d)
                shot("15-settings", d)
                closeDialog(d)
            }
        }

        step("login") {
            later { flows.logIn(project, "github.com") }
            def d = dialogTitled("Log In")
            if (d != null) {
                pause(2500)
                dumpTree("login", d)
                shot("16-login", d)
                closeDialog(d)
            }
        }

        step("log") {
            edt {
                def cm = tw.contentManager
                cm.setSelectedContent(cm.contents.find { it.displayName == "Log" })
            }
            pause(1500)
            def wrap = edt { all(tw.component).find { it.getClass().simpleName.contains("ActionButton") && it.showing && it.action.getClass().name.toLowerCase().contains("wrap") } }
            say("soft wrap button: ${wrap?.action?.getClass()?.name}")
            if (wrap != null) edt { press(wrap, 10, 10, MouseEvent.BUTTON1, false) }
            pause(1500)
            shot("14-log", frame)
            edt {
                def cm = tw.contentManager
                cm.setSelectedContent(cm.contents.find { it.displayName == "Stack" })
            }
        }

        say("DONE")
    } catch (Throwable t) {
        def sw = new StringWriter(); t.printStackTrace(new PrintWriter(sw)); say("FATAL\n$sw")
    }
}
"capture scenario scheduled"
