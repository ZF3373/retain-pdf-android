"use strict";

// Only this packaged script builds DOM nodes. The message is data, including on parse errors.
function renderAnswer(data) {
    const root = document.getElementById("answer");
    Object.assign(root.style, data.style);
    // Preserve finished formulas (including horizontal scroll) as the next tokens arrive.
    for (const [index, span] of data.spans.entries()) {
        const previous = root.children[index];
        const key = JSON.stringify(span);
        if (previous && previous.renderKey === key) continue;
        const node = document.createElement(span.link ? "a" : "span");
        node.renderKey = key;
        if (span.link) node.href = span.link;
        if (span.bold) node.style.fontWeight = "bold";
        if (span.italic) node.style.fontStyle = "italic";
        if (span.strike) node.style.textDecoration = "line-through";
        if (previous) root.replaceChild(node, previous);
        else root.appendChild(node);
        if (span.math) {
            try {
                katex.render(span.math, node, {
                    displayMode: span.display,
                    output: "htmlAndMathml",
                    throwOnError: true,
                    trust: false,
                    strict: "ignore",
                    maxExpand: 500,
                    maxSize: 20
                });
                node.className = span.display ? "formula display" : "formula";
                node.setAttribute("aria-label", span.math);
                continue;
            } catch (_) { /* Show the original TeX with delimiters. */ }
        }
        node.className = span.code ? "text code" : "text";
        node.textContent = span.text;
    }
    while (root.children.length > data.spans.length) root.lastChild.remove();
}

window.addEventListener("message", event => renderAnswer(JSON.parse(event.data)));
