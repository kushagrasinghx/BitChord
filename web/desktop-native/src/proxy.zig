//! Loopback proxy for origin-sensitive traffic. The Native shell has
//! no webRequest-style rewriting layer, so the page routes YouTube,
//! addon media and Listen Together requests through this server
//! (web/app's nativeShell routing), which strips/forges Origin the
//! way Electron rewrote headers in flight. Binds 127.0.0.1:48151
//! (first free of 48151..48160; the page assumes 48151), serves in a
//! detached thread per connection. WebSocket upgrades are refused
//! (501): the page connects party WebSockets directly instead.

const std = @import("std");
const Io = std.Io;

const Allocator = std.mem.Allocator;
const Header = std.http.Header;

const first_port: u16 = 48151;
const last_port: u16 = 48160;
const max_request_body: usize = 16 * 1024 * 1024;
const max_response_body: usize = 128 * 1024 * 1024;

const cors_header = Header{ .name = "Access-Control-Allow-Origin", .value = "*" };

pub fn start(io: Io, allocator: Allocator) !void {
    var port = first_port;
    while (port <= last_port) : (port += 1) {
        const text = std.fmt.allocPrint(allocator, "127.0.0.1:{d}", .{port}) catch continue;
        defer allocator.free(text);
        var addr = std.Io.net.IpAddress.parseLiteral(text) catch continue;
        const server = addr.listen(io, .{ .reuse_address = true }) catch continue;
        const thread = std.Thread.spawn(.{}, serveAll, .{ io, allocator, server }) catch {
            var s = server;
            s.deinit(io);
            continue;
        };
        thread.detach();
        std.debug.print("loopback proxy listening on 127.0.0.1:{d}\n", .{port});
        return;
    }
    return error.NoFreePort;
}

fn serveAll(io: Io, allocator: Allocator, server: std.Io.net.Server) !void {
    var srv = server;
    defer srv.deinit(io);
    while (true) {
        const stream = srv.accept(io) catch continue;
        const thread = std.Thread.spawn(.{}, serveConn, .{ io, allocator, stream }) catch {
            stream.close(io);
            continue;
        };
        thread.detach();
    }
}

const Conn = struct {
    io: Io,
    allocator: Allocator,
    stream: Io.net.Stream,
};

fn serveConn(io: Io, allocator: Allocator, stream: Io.net.Stream) void {
    var arena = std.heap.ArenaAllocator.init(allocator);
    defer arena.deinit();
    const alloc = arena.allocator();

    var read_buffer: [16384]u8 = undefined;
    var write_buffer: [16384]u8 = undefined;
    var stream_reader = Io.net.Stream.reader(stream, io, &read_buffer);
    var stream_writer = Io.net.Stream.writer(stream, io, &write_buffer);
    defer stream.close(io);

    var client = std.http.Client{ .allocator = alloc, .io = io };
    defer client.deinit();

    var server = std.http.Server.init(&stream_reader.interface, &stream_writer.interface);
    while (server.receiveHead()) |request| {
        var req = request;
        handle(&client, alloc, &req) catch break;
        // Per-request arena reset would invalidate the reused client
        // allocations; connection-scoped arena growth is bounded by
        // connection lifetime (keep-alive clients reset between
        // requests in practice by closing idle connections).
    } else |_| {}
}

fn eqlIgnoreCase(a: []const u8, b: []const u8) bool {
    return std.ascii.eqlIgnoreCase(a, b);
}

pub fn headerIsAny(name: []const u8, names: []const []const u8) bool {
    for (names) |n| {
        if (eqlIgnoreCase(name, n)) return true;
    }
    return false;
}

const Route = enum { yt, media, party };

fn handle(client: *std.http.Client, alloc: Allocator, request: *std.http.Server.Request) !void {
    const method = request.head.method;
    const target = try alloc.dupe(u8, request.head.target);

    // Copy headers first: initializing the body reader invalidates
    // the head-buffer slices.
    var all_headers: std.ArrayList(Header) = .empty;
    var it = request.iterateHeaders();
    while (it.next()) |h| {
        try all_headers.append(alloc, .{ .name = try alloc.dupe(u8, h.name), .value = try alloc.dupe(u8, h.value) });
    }
    const req_headers = all_headers.items;

    if (method == .OPTIONS) {
        var allow_headers: []const u8 = "*";
        for (req_headers) |h| {
            if (eqlIgnoreCase(h.name, "access-control-request-headers")) allow_headers = h.value;
        }
        try request.respond("", .{
            .status = .no_content,
            .extra_headers = &.{
                cors_header,
                .{ .name = "Access-Control-Allow-Methods", .value = "GET, POST, HEAD, OPTIONS" },
                .{ .name = "Access-Control-Allow-Headers", .value = allow_headers },
                .{ .name = "Access-Control-Max-Age", .value = "86400" },
            },
        });
        return;
    }

    if (std.mem.eql(u8, target, "/__bitchord-ping")) {
        try request.respond("bitchord", .{ .extra_headers = &.{cors_header} });
        return;
    }

    const route: Route = blk: {
        if (std.mem.startsWith(u8, target, "/yt/")) break :blk .yt;
        if (std.mem.startsWith(u8, target, "/media/")) break :blk .media;
        if (std.mem.startsWith(u8, target, "/party/")) break :blk .party;
        try request.respond("Not found", .{ .status = .not_found, .extra_headers = &.{cors_header} });
        return;
    };
    const prefix_len = switch (route) {
        .yt => @as(usize, 4),
        .media, .party => @as(usize, 7),
    };
    const rest = target[prefix_len..];
    const slash = std.mem.indexOfScalar(u8, rest, '/') orelse rest.len;
    const host = rest[0..slash];
    const path = if (slash < rest.len) rest[slash..] else "/";
    if (host.len == 0 or std.mem.indexOf(u8, host, "..") != null or
        std.mem.indexOfAny(u8, host, " \t@") != null)
    {
        try request.respond("", .{ .status = .bad_request, .extra_headers = &.{cors_header} });
        return;
    }

    // Party WebSocket upgrades go direct from the page (see the
    // module doc); refuse them here rather than half-proxying.
    if (route == .party) {
        for (req_headers) |h| {
            if (eqlIgnoreCase(h.name, "upgrade") and eqlIgnoreCase(h.value, "websocket")) {
                try request.respond("WebSocket upgrade via proxy is not supported", .{
                    .status = .not_implemented,
                    .extra_headers = &.{cors_header},
                });
                return;
            }
        }
    }
    if (route == .media and method != .GET and method != .HEAD) {
        try request.respond("", .{ .status = .method_not_allowed, .extra_headers = &.{cors_header} });
        return;
    }

    // Read the request body (if any) before responding.
    var body: []const u8 = "";
    if (method.requestHasBody()) {
        const reader = try request.readerExpectContinue(&.{});
        body = reader.allocRemaining(alloc, .limited(max_request_body)) catch {
            try request.respond("", .{ .status = .bad_gateway, .extra_headers = &.{cors_header} });
            return;
        };
    }

    const scheme: []const u8 = if (route == .party and
        (std.mem.startsWith(u8, host, "127.") or std.mem.eql(u8, host, "localhost") or std.mem.eql(u8, host, "[::1]")))
        "http"
    else
        "https";
    const upstream_url = try std.fmt.allocPrint(alloc, "{s}://{s}{s}", .{ scheme, host, path });

    var fwd: std.ArrayList(Header) = .empty;
    try buildForwardHeaders(alloc, route, method, target, host, path, req_headers, &fwd);

    // Stream the upstream response: headers go out as soon as the
    // upstream sends them and body chunks are piped straight through.
    // Buffering the whole body first (the old path) made every media
    // segment wait for its complete download before the player saw a
    // single byte — the dominant track-start latency in this shell.
    const bare_path = std.mem.sliceTo(path, '?');
    const upstream_fail = struct {
        fn respond502(req: *std.http.Server.Request, route_: Route, host_: []const u8, path_: []const u8) void {
            std.debug.print("proxy {s} {s}{s} -> upstream error\n", .{ @tagName(route_), host_, path_ });
            req.respond("", .{ .status = .bad_gateway, .extra_headers = &.{cors_header} }) catch {};
        }
    };
    const uri = std.Uri.parse(upstream_url) catch {
        upstream_fail.respond502(request, route, host, bare_path);
        return;
    };
    var req = client.request(method, uri, .{
        .extra_headers = fwd.items,
        .headers = .{ .accept_encoding = .omit },
        .redirect_behavior = if (method == .GET or method == .HEAD) @enumFromInt(3) else .unhandled,
    }) catch {
        upstream_fail.respond502(request, route, host, bare_path);
        return;
    };
    defer req.deinit();
    if (method.requestHasBody()) {
        req.transfer_encoding = .{ .content_length = body.len };
        var bw = req.sendBodyUnflushed(&.{}) catch {
            upstream_fail.respond502(request, route, host, bare_path);
            return;
        };
        bw.writer.writeAll(body) catch {
            upstream_fail.respond502(request, route, host, bare_path);
            return;
        };
        bw.end() catch {
            upstream_fail.respond502(request, route, host, bare_path);
            return;
        };
        req.connection.?.flush() catch {
            upstream_fail.respond502(request, route, host, bare_path);
            return;
        };
    } else {
        req.sendBodiless() catch {
            upstream_fail.respond502(request, route, host, bare_path);
            return;
        };
    }
    var redirect_buf: [8192]u8 = undefined;
    var resp = req.receiveHead(&redirect_buf) catch {
        upstream_fail.respond502(request, route, host, bare_path);
        return;
    };
    const status = resp.head.status;
    const upstream_len = resp.head.content_length;
    const is_identity = resp.head.content_encoding == .identity;
    var resp_headers: std.ArrayList(Header) = .empty;
    var hit = std.http.HeaderIterator.init(resp.head.bytes);
    while (hit.next()) |h| {
        try resp_headers.append(alloc, .{ .name = try alloc.dupe(u8, h.name), .value = try alloc.dupe(u8, h.value) });
    }
    const decompress_buffer: []u8 = switch (resp.head.content_encoding) {
        .identity => &.{},
        .zstd => try alloc.alloc(u8, std.compress.zstd.default_window_len),
        .deflate, .gzip => try alloc.alloc(u8, std.compress.flate.max_window_len),
        .compress => {
            try request.respond("", .{ .status = .bad_gateway, .extra_headers = &.{cors_header} });
            return;
        },
    };
    var transfer_buffer: [64]u8 = undefined;
    var decompress: std.http.Decompress = undefined;
    const reader = resp.readerDecompressing(&transfer_buffer, &decompress, decompress_buffer);

    var out_headers: std.ArrayList(Header) = .empty;
    for (resp_headers.items) |h| {
        if (eqlIgnoreCase(h.name, "content-length") or eqlIgnoreCase(h.name, "transfer-encoding") or
            eqlIgnoreCase(h.name, "connection") or eqlIgnoreCase(h.name, "content-encoding") or
            std.ascii.startsWithIgnoreCase(h.name, "access-control-"))
        {
            continue;
        }
        try out_headers.append(alloc, h);
    }
    try out_headers.append(alloc, cors_header);
    if (route == .media) {
        try out_headers.append(alloc, .{
            .name = "Access-Control-Expose-Headers",
            .value = "Content-Length, Content-Range, Content-Type, Accept-Ranges",
        });
    }
    var bw_buffer: [16384]u8 = undefined;
    var bw = request.respondStreaming(&bw_buffer, .{
        .content_length = if (method == .HEAD or is_identity) upstream_len else null,
        .respond_options = .{ .status = status, .extra_headers = out_headers.items },
    }) catch return;
    var chunk: [65536]u8 = undefined;
    var total: usize = 0;
    while (true) {
        const n = reader.readSliceShort(&chunk) catch break;
        if (n == 0) break;
        total += n;
        bw.writer.writeAll(chunk[0..n]) catch break;
        bw.flush() catch break;
    }
    bw.end() catch {};
    std.debug.print("proxy {s} {s}{s} -> {d} ({d} bytes)\n", .{ @tagName(route), host, bare_path, @intFromEnum(status), total });
}

fn buildForwardHeaders(
    alloc: Allocator,
    route: Route,
    method: std.http.Method,
    target: []const u8,
    host: []const u8,
    path: []const u8,
    req_headers: []const Header,
    fwd: *std.ArrayList(Header),
) !void {
    _ = method;
    switch (route) {
        .media => {
            for (req_headers) |h| {
                if (headerIsAny(h.name, &.{ "range", "if-range", "accept" })) {
                    try fwd.append(alloc, h);
                }
            }
            try fwd.append(alloc, .{ .name = "User-Agent", .value = "BitChord/native" });
        },
        .yt, .party => {
            const strip = [_][]const u8{
                "origin",     "referer",        "x-origin",         "host",
                "connection", "keep-alive",     "proxy-connection", "transfer-encoding",
                "upgrade",    "content-length", "accept-encoding",
            };
            for (req_headers) |h| {
                if (!headerIsAny(h.name, &strip)) try fwd.append(alloc, h);
            }
            if (route == .yt) {
                const jnn = std.mem.eql(u8, host, "www.youtube.com") and std.mem.startsWith(u8, path, "/api/jnn/");
                const vision_os = hasQueryValue(target, "c", "VISIONOS");
                const origin = ytOrigin(host);
                if (origin) |o| {
                    if (!jnn and !vision_os) {
                        try fwd.append(alloc, .{ .name = "Origin", .value = o });
                        const referer = try std.fmt.allocPrint(alloc, "{s}/", .{o});
                        try fwd.append(alloc, .{ .name = "Referer", .value = referer });
                        try fwd.append(alloc, .{ .name = "X-Origin", .value = o });
                    }
                }
                if (std.mem.startsWith(u8, path, "/youtubei/")) {
                    try fwd.append(alloc, .{ .name = "Content-Type", .value = "text/plain;charset=UTF-8" });
                }
            }
        },
    }
    try fwd.append(alloc, .{ .name = "Accept-Encoding", .value = "identity" });
}

fn ytOrigin(host: []const u8) ?[]const u8 {
    const pairs = [_][2][]const u8{
        .{ "music.youtube.com", "https://music.youtube.com" },
        .{ "www.youtube.com", "https://www.youtube.com" },
        .{ "youtube.com", "https://www.youtube.com" },
        .{ "s.youtube.com", "https://music.youtube.com" },
        .{ "googlevideo.com", "https://www.youtube.com" },
    };
    for (pairs) |p| {
        if (std.mem.eql(u8, host, p[0])) return p[1];
    }
    return null;
}

fn hasQueryValue(target: []const u8, key: []const u8, value: []const u8) bool {
    const q = std.mem.indexOfScalar(u8, target, '?') orelse return false;
    var it = std.mem.splitScalar(u8, target[q + 1 ..], '&');
    while (it.next()) |pair| {
        const eq = std.mem.indexOfScalar(u8, pair, '=') orelse continue;
        if (std.mem.eql(u8, pair[0..eq], key) and std.mem.eql(u8, pair[eq + 1 ..], value)) return true;
    }
    return false;
}

/// One-off fetch on a fresh client (bridge `yt.fetch`): redirects
/// followed for bodiless methods, passed through otherwise — the
/// same policy the proxy routes use.
pub fn fetchRaw(
    io: Io,
    alloc: Allocator,
    method: std.http.Method,
    url: []const u8,
    body: []const u8,
    headers: []const Header,
) !struct { std.http.Status, []Header, []u8 } {
    var client = std.http.Client{ .allocator = alloc, .io = io };
    defer client.deinit();
    return fetchUpstream(&client, alloc, method, url, body, headers);
}

fn fetchUpstream(
    client: *std.http.Client,
    alloc: Allocator,
    method: std.http.Method,
    url: []const u8,
    body: []const u8,
    headers: []const Header,
) !struct { std.http.Status, []Header, []u8 } {
    const uri = try std.Uri.parse(url);
    var req = try client.request(method, uri, .{
        .extra_headers = headers,
        // The proxy sends its own single `Accept-Encoding: identity`
        // (see buildForwardHeaders / ytFetch); the client's default
        // gzip/deflate offer alongside it made upstreams pick gzip,
        // which the raw body reader then forwarded compressed.
        .headers = .{ .accept_encoding = .omit },
        .redirect_behavior = if (method == .GET or method == .HEAD) @enumFromInt(3) else .unhandled,
    });
    defer req.deinit();

    if (method.requestHasBody()) {
        req.transfer_encoding = .{ .content_length = body.len };
        var bw = try req.sendBodyUnflushed(&.{});
        try bw.writer.writeAll(body);
        try bw.end();
        try req.connection.?.flush();
    } else {
        try req.sendBodiless();
    }

    var redirect_buf: [8192]u8 = undefined;
    var resp = try req.receiveHead(&redirect_buf);
    const status = resp.head.status;

    // Copy response headers before the body reader reuses buffers.
    var resp_headers: std.ArrayList(Header) = .empty;
    var hit = std.http.HeaderIterator.init(resp.head.bytes);
    while (hit.next()) |h| {
        try resp_headers.append(alloc, .{ .name = try alloc.dupe(u8, h.name), .value = try alloc.dupe(u8, h.value) });
    }

    // Decompress transparently if the upstream ignored our identity
    // request (the fetch() pattern): raw bodyReader would forward
    // gzip bytes labeled as identity and corrupt text formats.
    const decompress_buffer: []u8 = switch (resp.head.content_encoding) {
        .identity => &.{},
        .zstd => try alloc.alloc(u8, std.compress.zstd.default_window_len),
        .deflate, .gzip => try alloc.alloc(u8, std.compress.flate.max_window_len),
        .compress => return error.UnsupportedCompressionMethod,
    };
    var transfer_buffer: [64]u8 = undefined;
    var decompress: std.http.Decompress = undefined;
    const reader = resp.readerDecompressing(&transfer_buffer, &decompress, decompress_buffer);
    const resp_body = try reader.allocRemaining(alloc, .limited(max_response_body));
    return .{ status, resp_headers.items, resp_body };
}
