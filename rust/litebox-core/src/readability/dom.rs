use std::collections::HashSet;

use scraper::{Html, Node};
use url::Url;

pub(super) const MAX_DOM_DEPTH: usize = 256;
pub(super) type NodeId = usize;

const BLOCK_TAGS: [&str; 17] = [
    "address",
    "article",
    "aside",
    "blockquote",
    "div",
    "dl",
    "fieldset",
    "footer",
    "form",
    "h1",
    "h2",
    "h3",
    "h4",
    "h5",
    "h6",
    "header",
    "hr",
];

const EXTRA_BLOCK_TAGS: [&str; 9] = [
    "li", "main", "nav", "ol", "p", "pre", "section", "table", "ul",
];

#[derive(Debug, Clone)]
pub(super) struct DomElement {
    pub tag: String,
    pub attrs: Vec<(String, String)>,
}

impl DomElement {
    pub fn attr(&self, name: &str) -> Option<&str> {
        self.attrs
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case(name))
            .map(|(_, v)| v.as_str())
    }
}

#[derive(Debug, Clone)]
pub(super) enum NodeKind {
    Document,
    Element(DomElement),
    Text(String),
}

#[derive(Debug, Clone)]
pub(super) struct DomNode {
    pub kind: NodeKind,
    pub parent: Option<NodeId>,
    pub first_child: Option<NodeId>,
    pub last_child: Option<NodeId>,
    pub next_sibling: Option<NodeId>,
    pub prev_sibling: Option<NodeId>,
}

#[derive(Debug, Clone)]
pub(super) struct DomTree {
    nodes: Vec<DomNode>,
}

impl DomTree {
    #[cfg(test)]
    pub fn from_html(html: &str) -> Self {
        let doc = Html::parse_document(html);
        Self::from_document(&doc)
    }

    pub fn from_document(doc: &Html) -> Self {
        let mut tree = Self {
            nodes: vec![DomNode {
                kind: NodeKind::Document,
                parent: None,
                first_child: None,
                last_child: None,
                next_sibling: None,
                prev_sibling: None,
            }],
        };

        // Iterative DFS stack avoids native stack overflow on deeply nested HTML.
        let root_ref = doc.tree.root();
        let mut stack = Vec::new();
        for child in root_ref.children().rev() {
            stack.push((child, 0usize, 1usize));
        }

        while let Some((node_ref, parent_id, depth)) = stack.pop() {
            if depth > MAX_DOM_DEPTH {
                continue;
            }
            let kind = match node_ref.value() {
                Node::Element(el) => {
                    let tag = el.name().to_ascii_lowercase();
                    if matches!(tag.as_str(), "script" | "style" | "form") {
                        continue;
                    }
                    let attrs = el
                        .attrs()
                        .map(|(k, v)| (k.to_ascii_lowercase(), v.to_string()))
                        .collect();
                    NodeKind::Element(DomElement { tag, attrs })
                }
                Node::Text(t) => NodeKind::Text(t.text.to_string()),
                Node::Document
                | Node::Fragment
                | Node::Doctype(_)
                | Node::Comment(_)
                | Node::ProcessingInstruction(_) => continue,
            };

            let new_id = tree.alloc_node(kind);
            tree.append_child(parent_id, new_id);

            if matches!(
                tree.nodes.get(new_id).map(|n| &n.kind),
                Some(NodeKind::Element(_))
            ) {
                let next_depth = depth.saturating_add(1);
                if next_depth <= MAX_DOM_DEPTH {
                    for child in node_ref.children().rev() {
                        stack.push((child, new_id, next_depth));
                    }
                }
            }
        }

        tree
    }

    /// Applies deterministic DOM pre-cleaning passes:
    /// strip noise tags, unwrap unique `<noscript><img ...></noscript>`,
    /// normalize `<font>` -> `<span>`, and split `<br><br>+` runs into `<p>` wrappers.
    pub fn pre_clean(&mut self) {
        self.strip_noise_elements();
        self.unwrap_noscript_images();
        self.normalize_font_tags();
        self.normalize_consecutive_brs();
    }

    pub fn root(&self) -> NodeId {
        0
    }

    pub fn body(&self) -> Option<NodeId> {
        let mut stack = vec![0usize];
        while let Some(id) = stack.pop() {
            if let Some(el) = self.element(id) {
                if el.tag == "body" {
                    return Some(id);
                }
            }
            for child in self.children_rev_iter(id) {
                stack.push(child);
            }
        }
        None
    }

    pub fn node(&self, id: NodeId) -> Option<&DomNode> {
        self.nodes.get(id)
    }

    pub fn element(&self, id: NodeId) -> Option<&DomElement> {
        let node = self.nodes.get(id)?;
        node.parent?;
        match &node.kind {
            NodeKind::Element(el) => Some(el),
            _ => None,
        }
    }

    pub fn node_count(&self) -> usize {
        self.nodes.len()
    }

    #[cfg(test)]
    pub fn max_depth(&self) -> usize {
        let mut max_d = 0usize;
        let mut stack = vec![(0usize, 0usize)];
        while let Some((id, depth)) = stack.pop() {
            max_d = max_d.max(depth);
            for child in self.children_iter(id) {
                stack.push((child, depth.saturating_add(1)));
            }
        }
        max_d
    }

    pub fn children_iter(&self, id: NodeId) -> ChildrenIter<'_> {
        ChildrenIter {
            nodes: &self.nodes,
            next: self.nodes.get(id).and_then(|n| n.first_child),
            remaining: self.nodes.len(),
        }
    }

    pub fn children_rev_iter(&self, id: NodeId) -> ChildrenRevIter<'_> {
        ChildrenRevIter {
            nodes: &self.nodes,
            prev: self.nodes.get(id).and_then(|n| n.last_child),
            remaining: self.nodes.len(),
        }
    }

    pub fn ancestors_iter(&self, id: NodeId) -> AncestorsIter<'_> {
        AncestorsIter {
            nodes: &self.nodes,
            next: self.nodes.get(id).and_then(|n| n.parent),
            remaining: self.nodes.len(),
        }
    }

    pub fn children(&self, id: NodeId) -> Vec<NodeId> {
        self.children_iter(id).collect()
    }

    #[cfg(test)]
    pub fn ancestors(&self, id: NodeId) -> Vec<NodeId> {
        self.ancestors_iter(id).collect()
    }

    pub fn detach(&mut self, id: NodeId) {
        if id == 0 || id >= self.nodes.len() {
            return;
        }
        let (parent, prev, next) = match self.nodes.get(id) {
            Some(n) => (n.parent, n.prev_sibling, n.next_sibling),
            None => return,
        };
        if let Some(prev_id) = prev {
            if let Some(prev_node) = self.nodes.get_mut(prev_id) {
                prev_node.next_sibling = next;
            }
        } else if let Some(parent_id) = parent {
            if let Some(parent_node) = self.nodes.get_mut(parent_id) {
                if parent_node.first_child == Some(id) {
                    parent_node.first_child = next;
                }
            }
        }
        if let Some(next_id) = next {
            if let Some(next_node) = self.nodes.get_mut(next_id) {
                next_node.prev_sibling = prev;
            }
        } else if let Some(parent_id) = parent {
            if let Some(parent_node) = self.nodes.get_mut(parent_id) {
                if parent_node.last_child == Some(id) {
                    parent_node.last_child = prev;
                }
            }
        }
        if let Some(node) = self.nodes.get_mut(id) {
            node.parent = None;
            node.prev_sibling = None;
            node.next_sibling = None;
        }
    }

    pub fn rename_tag(&mut self, id: NodeId, new_tag: &str) {
        if let Some(DomNode {
            kind: NodeKind::Element(el),
            ..
        }) = self.nodes.get_mut(id)
        {
            el.tag = new_tag.to_ascii_lowercase();
        }
    }

    pub fn attr(&self, id: NodeId, name: &str) -> Option<&str> {
        self.element(id).and_then(|el| el.attr(name))
    }

    pub fn set_attr(&mut self, id: NodeId, name: &str, val: String) {
        if let Some(DomNode {
            kind: NodeKind::Element(el),
            ..
        }) = self.nodes.get_mut(id)
        {
            if let Some((_, existing)) = el
                .attrs
                .iter_mut()
                .find(|(k, _)| k.eq_ignore_ascii_case(name))
            {
                *existing = val;
            } else {
                el.attrs.push((name.to_ascii_lowercase(), val));
            }
        }
    }

    pub fn remove_attr(&mut self, id: NodeId, name: &str) {
        if let Some(DomNode {
            kind: NodeKind::Element(el),
            ..
        }) = self.nodes.get_mut(id)
        {
            el.attrs.retain(|(k, _)| !k.eq_ignore_ascii_case(name));
        }
    }

    pub fn inner_text(&self, id: NodeId) -> String {
        let mut out = String::new();
        let mut pending_space = false;
        enum Event {
            Enter(NodeId),
            ExitBlock,
        }
        let mut stack = vec![Event::Enter(id)];
        while let Some(ev) = stack.pop() {
            match ev {
                Event::ExitBlock => {
                    if !out.is_empty() {
                        pending_space = true;
                    }
                }
                Event::Enter(cur) => {
                    let Some(node) = self.nodes.get(cur) else {
                        continue;
                    };
                    match &node.kind {
                        NodeKind::Text(t) => {
                            for ch in t.chars() {
                                if ch.is_whitespace() {
                                    if !out.is_empty() {
                                        pending_space = true;
                                    }
                                } else {
                                    if pending_space {
                                        out.push(' ');
                                        pending_space = false;
                                    }
                                    out.push(ch);
                                }
                            }
                        }
                        NodeKind::Document => {
                            for child in self.children_rev_iter(cur) {
                                stack.push(Event::Enter(child));
                            }
                        }
                        NodeKind::Element(el) => {
                            let is_block = is_block_tag(&el.tag) || el.tag == "br";
                            if is_block {
                                if !out.is_empty() {
                                    pending_space = true;
                                }
                                stack.push(Event::ExitBlock);
                            }
                            for child in self.children_rev_iter(cur) {
                                stack.push(Event::Enter(child));
                            }
                        }
                    }
                }
            }
        }
        out
    }

    pub fn collapsed_text_stats(&self, id: NodeId, char_cap: Option<usize>) -> (usize, usize) {
        let mut char_len = 0usize;
        let mut commas = 0usize;
        let mut pending_space = false;
        enum Event {
            Enter(NodeId),
            ExitBlock,
        }
        let mut stack = vec![Event::Enter(id)];
        while let Some(ev) = stack.pop() {
            match ev {
                Event::ExitBlock => {
                    if char_len > 0 {
                        pending_space = true;
                    }
                }
                Event::Enter(cur) => {
                    let Some(node) = self.nodes.get(cur) else {
                        continue;
                    };
                    match &node.kind {
                        NodeKind::Text(t) => {
                            for ch in t.chars() {
                                if ch.is_whitespace() {
                                    if char_len > 0 {
                                        pending_space = true;
                                    }
                                } else {
                                    if pending_space {
                                        char_len += 1;
                                        pending_space = false;
                                        if char_cap.is_some_and(|cap| char_len >= cap) {
                                            return (char_len, commas);
                                        }
                                    }
                                    char_len += 1;
                                    if ch == ',' {
                                        commas += 1;
                                    }
                                    if char_cap.is_some_and(|cap| char_len >= cap) {
                                        return (char_len, commas);
                                    }
                                }
                            }
                        }
                        NodeKind::Document => {
                            for child in self.children_rev_iter(cur) {
                                stack.push(Event::Enter(child));
                            }
                        }
                        NodeKind::Element(el) => {
                            let is_block = is_block_tag(&el.tag) || el.tag == "br";
                            if is_block {
                                if char_len > 0 {
                                    pending_space = true;
                                }
                                stack.push(Event::ExitBlock);
                            }
                            for child in self.children_rev_iter(cur) {
                                stack.push(Event::Enter(child));
                            }
                        }
                    }
                }
            }
        }
        (char_len, commas)
    }

    pub fn collapsed_text_char_count(&self, id: NodeId, cap: Option<usize>) -> usize {
        self.collapsed_text_stats(id, cap).0
    }

    pub fn link_density_with_total(&self, id: NodeId, total_len: usize) -> f64 {
        if total_len == 0 {
            return 0.0;
        }
        let mut link_len = 0usize;
        let mut stack: Vec<NodeId> = self.children_rev_iter(id).collect();
        while let Some(cur) = stack.pop() {
            if let Some(el) = self.element(cur) {
                if el.tag == "a" {
                    link_len = link_len.saturating_add(self.collapsed_text_char_count(cur, None));
                    continue;
                }
            }
            for child in self.children_rev_iter(cur) {
                stack.push(child);
            }
        }
        (link_len as f64) / (total_len as f64)
    }

    pub fn link_density(&self, id: NodeId) -> f64 {
        let total_len = self.collapsed_text_char_count(id, None);
        self.link_density_with_total(id, total_len)
    }

    pub fn collapse_whitespace(input: &str) -> String {
        let mut out = String::with_capacity(input.len());
        let mut in_ws = true;
        for ch in input.chars() {
            if ch.is_whitespace() {
                if !in_ws {
                    out.push(' ');
                    in_ws = true;
                }
            } else {
                out.push(ch);
                in_ws = false;
            }
        }
        if out.ends_with(' ') {
            out.pop();
        }
        out
    }

    pub(super) fn alloc_node(&mut self, kind: NodeKind) -> NodeId {
        let id = self.nodes.len();
        self.nodes.push(DomNode {
            kind,
            parent: None,
            first_child: None,
            last_child: None,
            next_sibling: None,
            prev_sibling: None,
        });
        id
    }

    pub(super) fn append_child(&mut self, parent_id: NodeId, child_id: NodeId) {
        if parent_id >= self.nodes.len()
            || child_id == 0
            || child_id >= self.nodes.len()
            || parent_id == child_id
        {
            return;
        }
        self.detach(child_id);
        let tail = self.nodes.get(parent_id).and_then(|n| n.last_child);
        if let Some(tail_id) = tail {
            if let Some(tail_node) = self.nodes.get_mut(tail_id) {
                tail_node.next_sibling = Some(child_id);
            }
            if let Some(parent_node) = self.nodes.get_mut(parent_id) {
                parent_node.last_child = Some(child_id);
            }
            if let Some(child_node) = self.nodes.get_mut(child_id) {
                child_node.parent = Some(parent_id);
                child_node.prev_sibling = Some(tail_id);
                child_node.next_sibling = None;
            }
        } else {
            if let Some(parent_node) = self.nodes.get_mut(parent_id) {
                parent_node.first_child = Some(child_id);
                parent_node.last_child = Some(child_id);
            }
            if let Some(child_node) = self.nodes.get_mut(child_id) {
                child_node.parent = Some(parent_id);
                child_node.prev_sibling = None;
                child_node.next_sibling = None;
            }
        }
    }

    fn insert_before(&mut self, parent_id: NodeId, anchor_id: NodeId, child_id: NodeId) {
        if parent_id >= self.nodes.len()
            || anchor_id == 0
            || anchor_id >= self.nodes.len()
            || child_id == 0
            || child_id >= self.nodes.len()
            || parent_id == child_id
            || anchor_id == child_id
        {
            return;
        }
        if self.nodes.get(anchor_id).and_then(|n| n.parent) != Some(parent_id) {
            return;
        }
        self.detach(child_id);
        let prev = self.nodes.get(anchor_id).and_then(|n| n.prev_sibling);
        if let Some(prev_id) = prev {
            if let Some(prev_node) = self.nodes.get_mut(prev_id) {
                prev_node.next_sibling = Some(child_id);
            }
        } else if let Some(parent_node) = self.nodes.get_mut(parent_id) {
            if parent_node.first_child == Some(anchor_id) {
                parent_node.first_child = Some(child_id);
            }
        }
        if let Some(anchor_node) = self.nodes.get_mut(anchor_id) {
            anchor_node.prev_sibling = Some(child_id);
        }
        if let Some(child_node) = self.nodes.get_mut(child_id) {
            child_node.parent = Some(parent_id);
            child_node.prev_sibling = prev;
            child_node.next_sibling = Some(anchor_id);
        }
    }

    fn replace_node(&mut self, target_id: NodeId, replacement_id: NodeId) {
        if target_id == 0
            || replacement_id == 0
            || target_id >= self.nodes.len()
            || replacement_id >= self.nodes.len()
            || target_id == replacement_id
        {
            return;
        }
        self.detach(replacement_id);
        let (parent, prev, next) = match self.nodes.get(target_id) {
            Some(n) => (n.parent, n.prev_sibling, n.next_sibling),
            None => return,
        };
        if let Some(prev_id) = prev {
            if let Some(prev_node) = self.nodes.get_mut(prev_id) {
                prev_node.next_sibling = Some(replacement_id);
            }
        } else if let Some(parent_id) = parent {
            if let Some(parent_node) = self.nodes.get_mut(parent_id) {
                if parent_node.first_child == Some(target_id) {
                    parent_node.first_child = Some(replacement_id);
                }
            }
        }
        if let Some(next_id) = next {
            if let Some(next_node) = self.nodes.get_mut(next_id) {
                next_node.prev_sibling = Some(replacement_id);
            }
        } else if let Some(parent_id) = parent {
            if let Some(parent_node) = self.nodes.get_mut(parent_id) {
                if parent_node.last_child == Some(target_id) {
                    parent_node.last_child = Some(replacement_id);
                }
            }
        }
        if let Some(rep_node) = self.nodes.get_mut(replacement_id) {
            rep_node.parent = parent;
            rep_node.prev_sibling = prev;
            rep_node.next_sibling = next;
        }
        if let Some(target_node) = self.nodes.get_mut(target_id) {
            target_node.parent = None;
            target_node.prev_sibling = None;
            target_node.next_sibling = None;
        }
    }

    fn strip_noise_elements(&mut self) {
        let mut to_detach = Vec::new();
        let mut stack = vec![0usize];
        while let Some(id) = stack.pop() {
            if let Some(el) = self.element(id) {
                if matches!(el.tag.as_str(), "script" | "style" | "form") {
                    to_detach.push(id);
                    continue;
                }
            }
            for child in self.children_iter(id) {
                stack.push(child);
            }
        }
        for id in to_detach {
            self.detach(id);
        }
    }

    fn unwrap_noscript_images(&mut self) {
        let mut existing_img_srcs = HashSet::new();
        let mut noscript_ids = Vec::new();

        // Collect main-document <img src> values (outside <noscript>) and <noscript> nodes.
        let mut stack = vec![(0usize, false)];
        while let Some((id, inside_noscript)) = stack.pop() {
            let mut next_inside = inside_noscript;
            if let Some(el) = self.element(id) {
                if el.tag == "noscript" {
                    if !inside_noscript {
                        noscript_ids.push(id);
                    }
                    next_inside = true;
                } else if el.tag == "img" && !inside_noscript {
                    if let Some(src) = el.attr("src").map(str::trim).filter(|s| !s.is_empty()) {
                        existing_img_srcs.insert(src.to_string());
                    }
                }
            }
            for child in self.children_rev_iter(id) {
                stack.push((child, next_inside));
            }
        }

        for ns_id in noscript_ids {
            match self.extract_single_noscript_image(ns_id) {
                Some(NoscriptImg::ExistingNode(img_id, src_val)) => {
                    if existing_img_srcs.insert(src_val) {
                        self.replace_node(ns_id, img_id);
                    } else {
                        self.detach(ns_id);
                    }
                }
                Some(NoscriptImg::ParsedElement(el, src_val)) => {
                    if existing_img_srcs.insert(src_val) {
                        let img_id = self.alloc_node(NodeKind::Element(el));
                        self.replace_node(ns_id, img_id);
                    } else {
                        self.detach(ns_id);
                    }
                }
                None => self.detach(ns_id),
            }
        }
    }

    fn extract_single_noscript_image(&self, noscript_id: NodeId) -> Option<NoscriptImg> {
        let children = self.children(noscript_id);
        let mut element_children = Vec::new();
        let mut text_parts = Vec::new();
        let mut has_non_ws_text = false;

        for child_id in children {
            match self.nodes.get(child_id).map(|n| &n.kind) {
                Some(NodeKind::Text(t)) => {
                    if !t.trim().is_empty() {
                        has_non_ws_text = true;
                    }
                    text_parts.push(t.as_str());
                }
                Some(NodeKind::Element(_)) => element_children.push(child_id),
                _ => return None,
            }
        }

        if !element_children.is_empty() && !has_non_ws_text {
            if element_children.len() == 1 {
                if let Some(&img_id) = element_children.first() {
                    if let Some(el) = self.element(img_id) {
                        if el.tag == "img" {
                            let src = el.attr("src").map(str::trim).filter(|s| !s.is_empty())?;
                            return Some(NoscriptImg::ExistingNode(img_id, src.to_string()));
                        }
                    }
                }
            }
            return None;
        }

        if element_children.is_empty() && has_non_ws_text {
            let raw = text_parts.concat();
            let frag = Html::parse_fragment(&raw);
            let container = frag
                .tree
                .root()
                .children()
                .find(|c| {
                    c.value()
                        .as_element()
                        .is_some_and(|e| e.name().eq_ignore_ascii_case("html"))
                })
                .unwrap_or_else(|| frag.tree.root());

            let mut matched_img: Option<DomElement> = None;
            for node_ref in container.children() {
                match node_ref.value() {
                    Node::Text(t) if t.text.trim().is_empty() => {}
                    Node::Comment(_) => {}
                    Node::Element(el) if el.name().eq_ignore_ascii_case("img") => {
                        if matched_img.is_some() {
                            return None;
                        }
                        let attrs = el
                            .attrs()
                            .map(|(k, v)| (k.to_ascii_lowercase(), v.to_string()))
                            .collect();
                        matched_img = Some(DomElement {
                            tag: "img".to_string(),
                            attrs,
                        });
                    }
                    _ => return None,
                }
            }
            if let Some(img_el) = matched_img {
                let src = img_el
                    .attr("src")
                    .map(str::trim)
                    .filter(|s| !s.is_empty())?
                    .to_string();
                return Some(NoscriptImg::ParsedElement(img_el, src));
            }
        }

        None
    }

    fn normalize_font_tags(&mut self) {
        let font_ids: Vec<NodeId> = (0..self.nodes.len())
            .filter(|&id| self.element(id).is_some_and(|el| el.tag == "font"))
            .collect();
        for id in font_ids {
            self.rename_tag(id, "span");
        }
    }

    fn normalize_consecutive_brs(&mut self) {
        // Snapshot live element IDs in the tree to avoid visiting newly created <p> nodes.
        let mut element_ids = Vec::new();
        let mut stack = vec![0usize];
        while let Some(id) = stack.pop() {
            if self.element(id).is_some() {
                element_ids.push(id);
            }
            for child in self.children_rev_iter(id) {
                stack.push(child);
            }
        }

        for parent_id in element_ids {
            let children = self.children(parent_id);
            if !has_double_br(&self.nodes, &children) {
                continue;
            }
            let segments = split_at_double_br(&self.nodes, &children);
            for &child_id in &children {
                self.detach(child_id);
            }
            let mut produced = Vec::new();
            for seg in segments {
                self.collect_br_segment_nodes(&seg, &mut produced);
            }
            let is_p_parent = self.element(parent_id).is_some_and(|el| el.tag == "p");
            let grandparent = self.nodes.get(parent_id).and_then(|n| n.parent);
            if is_p_parent {
                if let Some(gp_id) = grandparent {
                    // Replace the outer <p> in place so <p><p>...</p></p> nesting is avoided.
                    for node_id in produced {
                        self.insert_before(gp_id, parent_id, node_id);
                    }
                    self.detach(parent_id);
                    continue;
                }
            }
            for node_id in produced {
                self.append_child(parent_id, node_id);
            }
        }
    }

    fn collect_br_segment_nodes(&mut self, segment: &[NodeId], out: &mut Vec<NodeId>) {
        let mut inline_run: Vec<NodeId> = Vec::new();
        for &node_id in segment {
            let is_block = self
                .element(node_id)
                .is_some_and(|el| is_block_tag(&el.tag));
            if is_block {
                self.flush_inline_run_as_p(&mut inline_run, out);
                out.push(node_id);
            } else {
                inline_run.push(node_id);
            }
        }
        self.flush_inline_run_as_p(&mut inline_run, out);
    }

    fn flush_inline_run_as_p(&mut self, run: &mut Vec<NodeId>, out: &mut Vec<NodeId>) {
        if run.is_empty() {
            return;
        }
        let has_meaningful = run
            .iter()
            .any(|&id| match self.nodes.get(id).map(|n| &n.kind) {
                Some(NodeKind::Text(t)) => !t.trim().is_empty(),
                Some(NodeKind::Element(_)) => true,
                _ => false,
            });
        if has_meaningful {
            let p_id = self.alloc_node(NodeKind::Element(DomElement {
                tag: "p".to_string(),
                attrs: Vec::new(),
            }));
            for child_id in run.drain(..) {
                self.append_child(p_id, child_id);
            }
            out.push(p_id);
        } else {
            run.clear();
        }
    }
}

enum NoscriptImg {
    ExistingNode(NodeId, String),
    ParsedElement(DomElement, String),
}

fn is_block_tag(tag: &str) -> bool {
    BLOCK_TAGS.contains(&tag) || EXTRA_BLOCK_TAGS.contains(&tag)
}

fn is_br(nodes: &[DomNode], id: NodeId) -> bool {
    matches!(
        nodes.get(id).map(|n| &n.kind),
        Some(NodeKind::Element(el)) if el.tag == "br"
    )
}

fn is_ws_text(nodes: &[DomNode], id: NodeId) -> bool {
    matches!(
        nodes.get(id).map(|n| &n.kind),
        Some(NodeKind::Text(t)) if t.trim().is_empty()
    )
}

fn double_br_run_end(nodes: &[DomNode], children: &[NodeId], start: usize) -> Option<usize> {
    if !children.get(start).is_some_and(|&id| is_br(nodes, id)) {
        return None;
    }
    let mut idx = start + 1;
    let mut br_count = 1usize;
    while let Some(&cid) = children.get(idx) {
        if is_br(nodes, cid) {
            br_count += 1;
            idx += 1;
        } else if is_ws_text(nodes, cid) {
            // Only consume whitespace if another <br> follows it.
            let mut peek = idx + 1;
            while let Some(&pid) = children.get(peek) {
                if is_ws_text(nodes, pid) {
                    peek += 1;
                } else {
                    break;
                }
            }
            if children.get(peek).is_some_and(|&pid| is_br(nodes, pid)) {
                idx = peek;
            } else {
                break;
            }
        } else {
            break;
        }
    }
    if br_count >= 2 {
        Some(idx)
    } else {
        None
    }
}

fn has_double_br(nodes: &[DomNode], children: &[NodeId]) -> bool {
    (0..children.len()).any(|i| double_br_run_end(nodes, children, i).is_some())
}

fn split_at_double_br(nodes: &[DomNode], children: &[NodeId]) -> Vec<Vec<NodeId>> {
    let mut segments = Vec::new();
    let mut current = Vec::new();
    let mut i = 0usize;
    while let Some(&cid) = children.get(i) {
        if let Some(end) = double_br_run_end(nodes, children, i) {
            if !current.is_empty() {
                segments.push(std::mem::take(&mut current));
            }
            i = end;
        } else {
            current.push(cid);
            i += 1;
        }
    }
    if !current.is_empty() {
        segments.push(current);
    }
    segments
}

pub(super) struct ChildrenIter<'a> {
    nodes: &'a [DomNode],
    next: Option<NodeId>,
    remaining: usize,
}

impl Iterator for ChildrenIter<'_> {
    type Item = NodeId;

    fn next(&mut self) -> Option<Self::Item> {
        if self.remaining == 0 {
            return None;
        }
        let cur = self.next?;
        self.remaining -= 1;
        self.next = self.nodes.get(cur).and_then(|n| n.next_sibling);
        Some(cur)
    }
}

pub(super) struct ChildrenRevIter<'a> {
    nodes: &'a [DomNode],
    prev: Option<NodeId>,
    remaining: usize,
}

impl Iterator for ChildrenRevIter<'_> {
    type Item = NodeId;

    fn next(&mut self) -> Option<Self::Item> {
        if self.remaining == 0 {
            return None;
        }
        let cur = self.prev?;
        self.remaining -= 1;
        self.prev = self.nodes.get(cur).and_then(|n| n.prev_sibling);
        Some(cur)
    }
}

pub(super) struct AncestorsIter<'a> {
    nodes: &'a [DomNode],
    next: Option<NodeId>,
    remaining: usize,
}

impl Iterator for AncestorsIter<'_> {
    type Item = NodeId;

    fn next(&mut self) -> Option<Self::Item> {
        if self.remaining == 0 {
            return None;
        }
        let cur = self.next?;
        self.remaining -= 1;
        self.next = self.nodes.get(cur).and_then(|n| n.parent);
        Some(cur)
    }
}

/// Resolves `raw` against `base` and returns `Some(url)` only for `http` / `https` URLs.
pub(crate) fn resolve_http_url(base: &Url, raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty()
        || crate::utils::starts_with_any_ascii_ci(
            trimmed,
            &["javascript:", "data:", "file:", "vbscript:"],
        )
    {
        return None;
    }
    let resolved = base.join(trimmed).ok()?;
    crate::utils::is_http_url(&resolved).then(|| resolved.into())
}
