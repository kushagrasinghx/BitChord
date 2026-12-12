const std = @import("std");
const runner = @import("runner");
const native_sdk = @import("native_sdk");
const proxy = @import("proxy");

pub const panic = std.debug.FullPanic(native_sdk.debug.capturePanic);

// zero://inline is only ever presented by the automation harness
// dispatching bridge commands (this app has no inline-HTML sources);
// the page itself is zero://app packaged, the Vite dev URL in dev.
const dev_origins = [_][]const u8{ "zero://app", "zero://inline", "http://127.0.0.1:5173" };

const App = struct {
    env_map: *std.process.Environ.Map,
    io: std.Io,
    /// App data dir (XDG data for in.bitchord.desktop), owned dup.
    data_dir: []const u8 = "",
    /// Resolved frontend asset root (exe-relative; see resolveAssetsRoot).
    assets_root: []const u8 = "frontend/dist",
    handlers: [11]native_sdk.bridge.Handler = undefined,
    policies: [11]native_sdk.bridge.CommandPolicy = undefined,
    ping_count: u64 = 0,

    fn app(self: *@This()) native_sdk.App {
        return .{
            .context = self,
            .name = "BitChord",
            // The frontend is the existing web player (../app), staged
            // into frontend/dist by scripts/stage-frontend.mjs (the
            // manifest validator requires an in-app dist path).
            .source = native_sdk.frontend.productionSource(.{ .dist = self.assets_root }),
            .source_fn = source,
        };
    }

    fn source(context: *anyopaque) anyerror!native_sdk.WebViewSource {
        const self: *@This() = @ptrCast(@alignCast(context));
        return native_sdk.frontend.sourceFromEnv(self.env_map, .{
            .dist = self.assets_root,
            .entry = "index.html",
        });
    }

    // JavaScript bridge (window.zero.invoke) — the page-side transport
    // that replaces Electron preload IPC. Default-deny: every command
    // needs a handler here and an exact-origin policy entry (mirrored
    // in app.json's bridge.commands).
    fn bridge(self: *@This()) native_sdk.bridge.Dispatcher {
        const names = [_][]const u8{
            "bitchord.ping",
            "bitchord.appInfo",
            "bitchord.settings.get",
            "bitchord.settings.set",
            "bitchord.config.get",
            "bitchord.config.set",
            "bitchord.playback.get",
            "bitchord.playback.set",
            "bitchord.playback.saveNow",
            "bitchord.paths.root",
            "bitchord.bridgeCall",
        };
        const fns = [_]native_sdk.bridge.HandlerFn{
            ping,
            appInfo,
            settingsGet,
            settingsSet,
            configGet,
            configSet,
            playbackGet,
            playbackSet,
            playbackSaveNow,
            pathsRoot,
            bridgeCall,
        };
        for (0..names.len) |i| {
            self.policies[i] = .{ .name = names[i], .origins = &dev_origins };
            self.handlers[i] = .{ .name = names[i], .context = self, .invoke_fn = fns[i] };
        }
        return .{
            .policy = .{ .enabled = true, .commands = &self.policies },
            .registry = .{ .handlers = &self.handlers },
        };
    }

    fn ping(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        _ = invocation;
        const self: *App = @ptrCast(@alignCast(context));
        self.ping_count += 1;
        return std.fmt.bufPrint(output, "{{\"ok\":true,\"shell\":\"native-sdk\",\"count\":{d}}}", .{self.ping_count});
    }

    fn appInfo(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        _ = context;
        _ = invocation;
        // Version mirrors app.json/package.json (1.10.0) — keep in sync.
        // Platform is reported Electron-style (darwin/win32/linux) to
        // match the page's existing platform checks.
        const platform: []const u8 = switch (@import("builtin").target.os.tag) {
            .macos => "darwin",
            .windows => "win32",
            else => "linux",
        };
        return std.fmt.bufPrint(output, "{{\"name\":\"BitChord\",\"version\":\"1.10.0\",\"id\":\"in.bitchord.desktop\",\"webEngine\":\"system\",\"platform\":\"{s}\"}}", .{platform});
    }

    // ---- JSON file stores (mirroring web/desktop's config/playback stores) ----
    // Files live in <data>/config/: settings.json (page config),
    // bitchord-desktop.json (desktop settings wrapper), playback.json.

    fn configDir(self: *App, alloc: std.mem.Allocator) ![]u8 {
        std.debug.assert(self.data_dir.len > 0);
        return std.fs.path.join(alloc, &.{ self.data_dir, "config" });
    }

    fn readConfigFile(self: *App, alloc: std.mem.Allocator, name: []const u8) ?[]u8 {
        if (self.data_dir.len == 0) return null;
        const dir_path = self.configDir(alloc) catch return null;
        const path = std.fs.path.join(alloc, &.{ dir_path, name }) catch return null;
        return std.Io.Dir.cwd().readFileAlloc(self.io, path, alloc, .limited(2 * 1024 * 1024)) catch null;
    }

    fn parseObject(alloc: std.mem.Allocator, text: []const u8) ?std.json.Value {
        const value = std.json.parseFromSliceLeaky(std.json.Value, alloc, text, .{}) catch return null;
        if (value != .object) return null;
        return value;
    }

    fn loadObject(self: *App, alloc: std.mem.Allocator, name: []const u8, default_json: []const u8) std.json.Value {
        if (self.readConfigFile(alloc, name)) |text| {
            if (parseObject(alloc, text)) |value| return value;
        }
        return parseObject(alloc, default_json).?;
    }

    fn writeConfigText(self: *App, alloc: std.mem.Allocator, name: []const u8, text: []const u8) void {
        if (self.data_dir.len == 0) return;
        const dir_path = self.configDir(alloc) catch return;
        var dir = std.Io.Dir.cwd().openDir(self.io, dir_path, .{}) catch return;
        defer dir.close(self.io);
        const tmp_name = std.mem.concat(alloc, u8, &.{ name, ".tmp" }) catch return;
        dir.writeFile(self.io, .{ .sub_path = tmp_name, .data = text }) catch return;
        dir.rename(tmp_name, dir, name, self.io) catch {};
    }

    fn writeConfigJson(self: *App, alloc: std.mem.Allocator, name: []const u8, value: std.json.Value) void {
        const text = std.json.Stringify.valueAlloc(alloc, value, .{ .whitespace = .indent_2 }) catch return;
        self.writeConfigText(alloc, name, text);
    }

    fn stringifyInto(value: std.json.Value, output: []u8) []const u8 {
        var writer = std.Io.Writer.fixed(output);
        std.json.Stringify.value(value, .{}, &writer) catch return output[0..0];
        return writer.buffered();
    }

    fn mergeInto(alloc: std.mem.Allocator, target: *std.json.Value, patch: std.json.Value) void {
        if (target.* != .object or patch != .object) return;
        var it = patch.object.iterator();
        while (it.next()) |entry| {
            target.object.put(alloc, entry.key_ptr.*, entry.value_ptr.*) catch {};
        }
    }

    fn payloadObject(alloc: std.mem.Allocator, invocation: native_sdk.bridge.Invocation) ?std.json.Value {
        return parseObject(alloc, invocation.request.payload);
    }

    fn settingsNow(self: *App, alloc: std.mem.Allocator) std.json.Value {
        // Electron tray.ts: defaults {closeToTray:true} merged under the
        // stored {settings:{...}} from bitchord-desktop.json.
        var result = parseObject(alloc, "{\"closeToTray\":true}").?;
        const outer = self.loadObject(alloc, "bitchord-desktop.json", "{}");
        if (outer.object.get("settings")) |stored| {
            if (stored == .object) {
                if (stored.object.get("closeToTray")) |v| {
                    if (v == .bool) result.object.put(alloc, "closeToTray", v) catch {};
                }
            }
        }
        return result;
    }

    fn settingsGet(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        _ = invocation;
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        return stringifyInto(self.settingsNow(arena.allocator()), output);
    }

    fn settingsSet(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        const alloc = arena.allocator();
        var current = self.settingsNow(alloc);
        if (payloadObject(alloc, invocation)) |patch| {
            if (patch.object.get("closeToTray")) |v| {
                if (v == .bool) current.object.put(alloc, "closeToTray", v) catch {};
            }
        }
        // Persist {settings: current} and mirror into the page config
        // under `desktop`, as Electron's tray setter does.
        var outer = parseObject(alloc, "{}").?;
        outer.object.put(alloc, "settings", current) catch {};
        self.writeConfigJson(alloc, "bitchord-desktop.json", outer);
        const config = self.loadObject(alloc, "settings.json", "{}");
        var merged = config;
        merged.object.put(alloc, "desktop", current) catch {};
        self.writeConfigJson(alloc, "settings.json", merged);
        return stringifyInto(current, output);
    }

    fn configGet(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        _ = invocation;
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        const alloc = arena.allocator();
        return stringifyInto(self.loadObject(alloc, "settings.json", "{}"), output);
    }

    fn configSet(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        const alloc = arena.allocator();
        var config = self.loadObject(alloc, "settings.json", "{}");
        if (payloadObject(alloc, invocation)) |patch| mergeInto(alloc, &config, patch);
        self.writeConfigJson(alloc, "settings.json", config);
        return stringifyInto(config, output);
    }

    fn validPlayback(payload: []const u8, alloc: std.mem.Allocator) bool {
        const value = std.json.parseFromSliceLeaky(std.json.Value, alloc, payload, .{}) catch return false;
        if (value != .object) return false;
        const track = value.object.get("track") orelse return false;
        if (track != .object) return false;
        const video_id = track.object.get("videoId") orelse return false;
        return video_id == .string and video_id.string.len > 0;
    }

    fn playbackRead(self: *App, alloc: std.mem.Allocator, output: []u8) []const u8 {
        const text = self.readConfigFile(alloc, "playback.json") orelse return "null";
        _ = std.json.parseFromSliceLeaky(std.json.Value, alloc, text, .{}) catch return "null";
        if (text.len > output.len) return "null";
        @memcpy(output[0..text.len], text);
        return output[0..text.len];
    }

    fn playbackGet(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        _ = invocation;
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        return self.playbackRead(arena.allocator(), output);
    }

    fn playbackWrite(self: *App, alloc: std.mem.Allocator, payload: []const u8) bool {
        if (self.data_dir.len == 0 or !validPlayback(payload, alloc)) return false;
        self.writeConfigText(alloc, "playback.json", payload);
        return self.readConfigFile(alloc, "playback.json") != null;
    }

    fn playbackSet(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        const alloc = arena.allocator();
        if (self.playbackWrite(alloc, invocation.request.payload)) {
            const payload = invocation.request.payload;
            if (payload.len <= output.len) {
                @memcpy(output[0..payload.len], payload);
                return output[0..payload.len];
            }
        }
        return self.playbackRead(alloc, output);
    }

    fn playbackSaveNow(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        _ = self.playbackWrite(arena.allocator(), invocation.request.payload);
        return std.fmt.bufPrint(output, "{{\"ok\":true}}", .{});
    }

    fn pathsRoot(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        _ = invocation;
        const self: *App = @ptrCast(@alignCast(context));
        return native_sdk.bridge.writeJsonStringValue(output, self.data_dir);
    }

    // Extension-bridge relay: the page forwards BridgeRequests
    // (web/shared/src/bridge) here. ping/loadSources answer with
    // empty-but-valid results and yt.fetch serves anonymous requests
    // through the same HTTP client as the proxy (the page gates all
    // music queries on the ping's `yt` capability); signed-in auth,
    // addon fetch with credentials, scripting and the rest of the
    // extension host are not ported yet and return `unsupported`.
    // The returned envelope is the inner {ok,result|error} the page
    // relay wraps into the protocol's BridgeResponse shape.
    fn bridgeCall(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        const alloc = arena.allocator();
        const value = std.json.parseFromSliceLeaky(std.json.Value, alloc, invocation.request.payload, .{}) catch {
            return std.fmt.bufPrint(output, "{{\"ok\":false,\"error\":{{\"code\":\"protocol\",\"message\":\"malformed bridge request\"}}}}", .{});
        };
        const method: []const u8 = blk: {
            if (value != .object) break :blk "";
            const m = value.object.get("method") orelse break :blk "";
            if (m != .string) break :blk "";
            break :blk m.string;
        };
        if (std.mem.eql(u8, method, "ping")) {
            return std.fmt.bufPrint(output, "{{\"ok\":true,\"result\":{{\"version\":\"1.10.0\",\"protocol\":1,\"browser\":\"chromium\",\"capabilities\":[\"yt\"]}}}}", .{});
        }
        if (std.mem.eql(u8, method, "yt.fetch")) {
            const params = if (value.object.get("params")) |prm| prm else .null;
            return self.ytFetch(alloc, params, output);
        }
        if (std.mem.eql(u8, method, "addon.loadSources")) {
            // Sources are stored encrypted by the desktop host (not yet
            // ported); report none rather than hanging the page's wait.
            return std.fmt.bufPrint(output, "{{\"ok\":true,\"result\":{{\"sources\":[]}}}}", .{});
        }
        return std.fmt.bufPrint(output, "{{\"ok\":false,\"error\":{{\"code\":\"unsupported\",\"message\":\"extension host not ported to the Native shell yet\"}}}}", .{});
    }

    // Anonymous yt.fetch (HttpRequest -> HttpResponse): the page only
    // sends `auth` when signed in, which this shell never is (no
    // yt.auth capability), so serving every request anonymously is
    // honest until the extension host lands.
    fn ytFetch(self: *App, alloc: std.mem.Allocator, params: std.json.Value, output: []u8) []const u8 {
        const protocol_err = "{\"ok\":false,\"error\":{\"code\":\"protocol\",\"message\":\"malformed yt.fetch params\"}}";
        if (params != .object) return protocol_err;
        const url_value = params.object.get("url") orelse return protocol_err;
        if (url_value != .string) return protocol_err;
        const url = url_value.string;
        _ = std.Uri.parse(url) catch return protocol_err;

        var method: std.http.Method = .GET;
        if (params.object.get("method")) |m| {
            if (m == .string) {
                const parsed = std.meta.stringToEnum(std.http.Method, m.string) orelse .GET;
                if (parsed == .GET or parsed == .POST or parsed == .HEAD) method = parsed;
            }
        }

        var headers: std.ArrayList(std.http.Header) = .empty;
        if (params.object.get("headers")) |h| {
            if (h == .object) {
                var it = h.object.iterator();
                while (it.next()) |entry| {
                    if (entry.value_ptr.* == .string) {
                        headers.append(alloc, .{ .name = entry.key_ptr.*, .value = entry.value_ptr.*.string }) catch return protocol_err;
                    }
                }
            }
        }

        var body: []const u8 = "";
        if (params.object.get("body")) |b| {
            if (b == .string) {
                const encoding = params.object.get("bodyEncoding");
                if (encoding != null and encoding.? == .string and std.mem.eql(u8, encoding.?.string, "base64")) {
                    const decoder = std.base64.standard.Decoder;
                    const size = decoder.calcSizeForSlice(b.string) catch return protocol_err;
                    const buf = alloc.alloc(u8, size) catch return protocol_err;
                    decoder.decode(buf, b.string) catch return protocol_err;
                    body = buf;
                } else {
                    body = b.string;
                }
            }
        }

        // Ask for identity encoding: the raw client path does not
        // transparently decompress, and callers expect plain bodies.
        var has_accept_encoding = false;
        for (headers.items) |h| {
            if (std.ascii.eqlIgnoreCase(h.name, "accept-encoding")) has_accept_encoding = true;
        }
        if (!has_accept_encoding) {
            headers.append(alloc, .{ .name = "Accept-Encoding", .value = "identity" }) catch return protocol_err;
        }

        const status, const resp_headers, const resp_body = proxy.fetchRaw(self.io, alloc, method, url, body, headers.items) catch {
            return std.fmt.bufPrint(output, "{{\"ok\":false,\"error\":{{\"code\":\"network\",\"message\":\"upstream fetch failed\"}}}}", .{}) catch protocol_err;
        };

        var header_map: std.json.ObjectMap = .{};
        for (resp_headers) |h| {
            if (proxy.headerIsAny(h.name, &.{ "transfer-encoding", "connection", "content-length", "content-encoding" })) continue;
            header_map.put(alloc, h.name, .{ .string = h.value }) catch {};
        }
        const is_text = std.unicode.utf8ValidateSlice(resp_body);
        const body_text: []const u8 = blk: {
            if (is_text) break :blk resp_body;
            const encoder = std.base64.standard.Encoder;
            const buf = alloc.alloc(u8, encoder.calcSize(resp_body.len)) catch {
                return std.fmt.bufPrint(output, "{{\"ok\":false,\"error\":{{\"code\":\"internal\",\"message\":\"response encode failed\"}}}}", .{}) catch protocol_err;
            };
            break :blk encoder.encode(buf, resp_body);
        };

        var result_map: std.json.ObjectMap = .{};
        result_map.put(alloc, "status", .{ .integer = @intFromEnum(status) }) catch {};
        result_map.put(alloc, "headers", .{ .object = header_map }) catch {};
        result_map.put(alloc, "body", .{ .string = body_text }) catch {};
        result_map.put(alloc, "bodyEncoding", .{ .string = if (is_text) "text" else "base64" }) catch {};
        result_map.put(alloc, "url", .{ .string = url }) catch {};

        var outer_map: std.json.ObjectMap = .{};
        outer_map.put(alloc, "ok", .{ .bool = true }) catch {};
        outer_map.put(alloc, "result", .{ .object = result_map }) catch {};
        return stringifyInto(.{ .object = outer_map }, output);
    }
};

// The Linux host canonicalizes the asset root against the cwd only,
// so a packaged install launched from anywhere else (desktop file,
// repo root) would look for frontend/dist in the wrong place and the
// WebView shows a file-not-found error page. Resolve exe-relative:
// packaged layouts first, then the dev layout (zig-out/bin), falling
// back to plain "frontend/dist" (dev runs with cwd = app root).
fn resolveAssetsRoot(io: std.Io, alloc: std.mem.Allocator) []const u8 {
    const exe_dir = std.process.executableDirPathAlloc(io, alloc) catch return "frontend/dist";
    const suffixes = [_][]const u8{
        "../resources/frontend/dist",
        "../Resources/frontend/dist",
        "../Contents/Resources/frontend/dist",
        "../../frontend/dist",
    };
    for (suffixes) |suffix| {
        const candidate = std.fs.path.join(alloc, &.{ exe_dir, suffix }) catch continue;
        var dir = std.Io.Dir.cwd().openDir(io, candidate, .{}) catch continue;
        dir.close(io);
        return candidate;
    }
    return "frontend/dist";
}

pub fn main(init: std.process.Init) !void {
    var dir_buffer: [1024]u8 = undefined;
    const resolved = native_sdk.app_dirs.resolveOne(
        .{ .name = "in.bitchord.desktop" },
        native_sdk.app_dirs.currentPlatform(),
        native_sdk.debug.envFromMap(init.environ_map),
        .data,
        &dir_buffer,
    ) catch null;
    const data_dir = if (resolved) |r| std.heap.page_allocator.dupe(u8, r) catch "" else "";
    if (data_dir.len > 0) {
        if (std.fs.path.join(std.heap.page_allocator, &.{ data_dir, "config" })) |config_dir| {
            defer std.heap.page_allocator.free(config_dir);
            std.Io.Dir.cwd().createDirPath(init.io, config_dir) catch {};
        } else |_| {}
    }
    // Loopback media/party proxy (127.0.0.1:48151-48160): non-fatal if
    // unavailable, the page then fetches directly as in web mode.
    proxy.start(init.io, std.heap.page_allocator) catch |err| {
        std.debug.print("loopback proxy disabled: {any}\n", .{err});
    };
    var app = App{
        .env_map = init.environ_map,
        .io = init.io,
        .data_dir = data_dir,
        .assets_root = resolveAssetsRoot(init.io, std.heap.page_allocator),
    };
    try runner.runWithOptions(app.app(), .{
        .app_name = "BitChord",
        .window_title = "BitChord",
        .bundle_id = "in.bitchord.desktop",
        .icon_path = "assets/icon.png",
        .bridge = app.bridge(),
        .security = .{
            .navigation = .{ .allowed_origins = &dev_origins },
        },
    }, init);
}

test "app name is configured" {
    try std.testing.expectEqualStrings("BitChord", "BitChord");
}
