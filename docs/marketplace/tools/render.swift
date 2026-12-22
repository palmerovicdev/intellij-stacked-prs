// Renders HTML pages to PNG with the WebKit of macOS, at 2x: no browser needed.
//   swift render.swift ROOT WIDTH HEIGHT page.html out.png [page.html out.png ...]
// ROOT is the only folder the pages may read.
import AppKit
import WebKit

let args = CommandLine.arguments
let root = URL(fileURLWithPath: args[1])
let size = NSSize(width: Int(args[2])!, height: Int(args[3])!)
var jobs = stride(from: 4, to: args.count - 1, by: 2).map { (args[$0], args[$0 + 1]) }

func fail(_ text: String) -> Never {
    FileHandle.standardError.write((text + "\n").data(using: .utf8)!)
    exit(1)
}

final class Renderer: NSObject, WKNavigationDelegate {
    let view = WKWebView(frame: NSRect(origin: .zero, size: size))

    func next() {
        guard let job = jobs.first else { exit(0) }
        view.navigationDelegate = self
        view.loadFileURL(URL(fileURLWithPath: job.0), allowingReadAccessTo: root)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { self.snapshot() }
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        fail("could not load \(jobs[0].0): \(error)")
    }

    func snapshot() {
        let config = WKSnapshotConfiguration()
        config.rect = view.bounds
        // In points of the screen: on a 1x screen it takes twice as many for the same pixels.
        config.snapshotWidth = NSNumber(value: Double(size.width) * 2 / Double(NSScreen.main?.backingScaleFactor ?? 1))
        view.takeSnapshot(with: config) { image, error in
            guard let cg = image?.cgImage(forProposedRect: nil, context: nil, hints: nil) else { fail("no image: \(String(describing: error))") }
            guard cg.width == Int(size.width) * 2 else { fail("image is \(cg.width) px wide") }
            let png = NSBitmapImageRep(cgImage: cg).representation(using: .png, properties: [:])!
            try! png.write(to: URL(fileURLWithPath: jobs[0].1))
            jobs.removeFirst()
            self.next()
        }
    }
}

let app = NSApplication.shared
app.setActivationPolicy(.prohibited)
let renderer = Renderer()
renderer.next()
app.run()
