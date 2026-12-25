import Foundation
import libxml2

/// Ref-counted owner of a `libxml2` `xmlDocPtr`, preventing use-after-free when
/// `Libxml2HtmlNode` instances outlive the parent document wrapper.
final class XmlDocBox: @unchecked Sendable {
    let doc: xmlDocPtr

    init(_ doc: xmlDocPtr) {
        self.doc = doc
    }

    deinit {
        xmlFreeDoc(doc)
    }
}

/// Pure-Swift HTML5 + XPath 1.0 + bounded CSS selector engine backed by Apple's system `libxml2`.
///
/// Key safety invariants:
/// - `XmlDocBox` shares `xmlDocPtr` lifetime across all child nodes.
/// - `isolate(baseUri:)` performs a deep `xmlCopyNode(node, 1)` into a brand-new `xmlNewDoc`
///   so absolute expressions such as `(//a)[1]` cannot escape to sibling cards or the original doc.
/// - `hasAncestorMatching(_:)` evaluates `ancestor-or-self::*` predicates (matching Jsoup `closest()`).
public final class Libxml2HtmlNode: @unchecked Sendable {
    private let docBox: XmlDocBox
    private let nodePtr: xmlNodePtr
    public let baseUri: String

    init(docBox: XmlDocBox, nodePtr: xmlNodePtr, baseUri: String) {
        self.docBox = docBox
        self.nodePtr = nodePtr
        self.baseUri = baseUri
    }

    public static func parse(html: String, baseUri: String = "") -> Libxml2HtmlNode {
        let data = Data(html.utf8)
        let options: Int32 = Int32(
            HTML_PARSE_RECOVER.rawValue |
            HTML_PARSE_NOERROR.rawValue |
            HTML_PARSE_NOWARNING.rawValue |
            HTML_PARSE_NONET.rawValue
        )
        let doc: xmlDocPtr? = data.withUnsafeBytes { rawBuf in
            let ptr = rawBuf.bindMemory(to: CChar.self).baseAddress
            return htmlReadMemory(ptr, Int32(data.count), baseUri, "UTF-8", options)
        }
        let validDoc: xmlDocPtr
        if let parsed = doc {
            validDoc = parsed
        } else {
            validDoc = htmlNewDoc(nil, nil)
        }
        let box = XmlDocBox(validDoc)
        let root: xmlNodePtr = xmlDocGetRootElement(validDoc) ?? UnsafeMutableRawPointer(validDoc).assumingMemoryBound(to: xmlNode.self)
        return Libxml2HtmlNode(docBox: box, nodePtr: root, baseUri: baseUri)
    }

    public func text() -> String {
        guard let content = xmlNodeGetContent(nodePtr) else { return "" }
        defer { xmlFree(content) }
        return String(cString: content)
    }

    public func attr(_ name: String) -> String {
        guard !name.isEmpty else { return "" }
        guard let prop = xmlGetProp(nodePtr, name) else { return "" }
        defer { xmlFree(prop) }
        return String(cString: prop)
    }

    public func id() -> String {
        attr("id")
    }

    public func selectXpath(_ xpath: String) -> [Libxml2HtmlNode] {
        let trimmed = xpath.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return [] }
        guard let ctx = xmlXPathNewContext(docBox.doc) else { return [] }
        defer { xmlXPathFreeContext(ctx) }
        ctx.pointee.node = nodePtr

        guard let obj = xmlXPathEvalExpression(trimmed, ctx) else { return [] }
        defer { xmlXPathFreeObject(obj) }

        guard let nodeSet = obj.pointee.nodesetval else { return [] }
        let count = Int(nodeSet.pointee.nodeNr)
        guard count > 0, let tab = nodeSet.pointee.nodeTab else { return [] }

        var results: [Libxml2HtmlNode] = []
        results.reserveCapacity(count)
        for i in 0..<count {
            if let child = tab[i] {
                results.append(Libxml2HtmlNode(docBox: docBox, nodePtr: child, baseUri: baseUri))
            }
        }
        return results
    }

    public func selectCss(_ css: String) -> [Libxml2HtmlNode] {
        let xpath = Self.cssSelectorListToXpath(css, axisPrefix: ".//")
        guard !xpath.isEmpty else { return [] }
        return selectXpath(xpath)
    }

    public func hasAncestorMatching(_ css: String) -> Bool {
        let xpath = Self.cssSelectorListToXpath(css, axisPrefix: "ancestor-or-self::")
        guard !xpath.isEmpty else { return false }
        return !selectXpath(xpath).isEmpty
    }

    public func isolate(baseUri: String) -> Libxml2HtmlNode {
        guard let newDoc = xmlNewDoc("1.0") else {
            return Libxml2HtmlNode.parse(html: "", baseUri: baseUri)
        }
        let box = XmlDocBox(newDoc)
        if let copied = xmlCopyNode(nodePtr, 1) {
            xmlDocSetRootElement(newDoc, copied)
            return Libxml2HtmlNode(docBox: box, nodePtr: copied, baseUri: baseUri)
        }
        let fallbackRoot = xmlNewNode(nil, "div")!
        xmlDocSetRootElement(newDoc, fallbackRoot)
        return Libxml2HtmlNode(docBox: box, nodePtr: fallbackRoot, baseUri: baseUri)
    }

    // MARK: - Bounded CSS Selector -> XPath Translator

    static func cssSelectorListToXpath(_ css: String, axisPrefix: String) -> String {
        let parts = css.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        let translated = parts.compactMap { translateSingleSelector($0, axisPrefix: axisPrefix) }
        return translated.joined(separator: " | ")
    }

    private static func translateSingleSelector(_ selector: String, axisPrefix: String) -> String? {
        // Support descendant combinators like "div.card a[href]" as well as single simple selectors
        let tokens = selector.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        guard !tokens.isEmpty else { return nil }
        if tokens.count == 1 {
            return translateSimpleSelector(tokens[0], axisPrefix: axisPrefix)
        }
        var xpath = ""
        for (idx, token) in tokens.enumerated() {
            let prefix = idx == 0 ? axisPrefix : "//"
            guard let step = translateSimpleSelector(token, axisPrefix: prefix) else { return nil }
            xpath += step
        }
        return xpath
    }

    private static func translateSimpleSelector(_ raw: String, axisPrefix: String) -> String? {
        var s = raw
        var tag = "*"
        var predicates: [String] = []

        // Extract leading tag name if present
        var idx = s.startIndex
        while idx < s.endIndex {
            let ch = s[idx]
            if ch == "#" || ch == "." || ch == "[" { break }
            idx = s.index(after: idx)
        }
        if idx > s.startIndex {
            tag = String(s[..<idx]).lowercased()
            s = String(s[idx...])
        }

        // Parse remaining #id, .class, and [attr(=value)] tokens
        var cur = s.startIndex
        while cur < s.endIndex {
            let ch = s[cur]
            if ch == "#" {
                let start = s.index(after: cur)
                var end = start
                while end < s.endIndex && s[end] != "#" && s[end] != "." && s[end] != "[" {
                    end = s.index(after: end)
                }
                let idVal = String(s[start..<end])
                if !idVal.isEmpty {
                    predicates.append("@id=\(xpathLiteral(idVal))")
                }
                cur = end
            } else if ch == "." {
                let start = s.index(after: cur)
                var end = start
                while end < s.endIndex && s[end] != "#" && s[end] != "." && s[end] != "[" {
                    end = s.index(after: end)
                }
                let cls = String(s[start..<end])
                if !cls.isEmpty {
                    predicates.append("contains(concat(' ', normalize-space(@class), ' '), \(xpathLiteral(" \(cls) ")))")
                }
                cur = end
            } else if ch == "[" {
                guard let closeIdx = s[cur...].firstIndex(of: "]") else { break }
                let inside = String(s[s.index(after: cur)..<closeIdx]).trimmingCharacters(in: .whitespaces)
                if let eqIdx = inside.firstIndex(of: "=") {
                    let attrName = String(inside[..<eqIdx]).trimmingCharacters(in: .whitespaces)
                    var attrVal = String(inside[inside.index(after: eqIdx)...]).trimmingCharacters(in: .whitespaces)
                    if (attrVal.hasPrefix("\"") && attrVal.hasSuffix("\"")) ||
                        (attrVal.hasPrefix("'") && attrVal.hasSuffix("'")) {
                        attrVal = String(attrVal.dropFirst().dropLast())
                    }
                    if !attrName.isEmpty {
                        predicates.append("@\(attrName)=\(xpathLiteral(attrVal))")
                    }
                } else if !inside.isEmpty {
                    predicates.append("@\(inside)")
                }
                cur = s.index(after: closeIdx)
            } else {
                cur = s.index(after: cur)
            }
        }

        let predPart = predicates.map { "[\($0)]" }.joined()
        return "\(axisPrefix)\(tag)\(predPart)"
    }

    private static func xpathLiteral(_ value: String) -> String {
        if !value.contains("'") {
            return "'\(value)'"
        }
        if !value.contains("\"") {
            return "\"\(value)\""
        }
        let parts = value.split(separator: "'", omittingEmptySubsequences: false).map { "'\($0)'" }
        return "concat(\(parts.joined(separator: ", \"'\", ")))"
    }
}
