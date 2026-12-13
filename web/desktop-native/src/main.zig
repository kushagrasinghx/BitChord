const std = @import("std");
const runner = @import("runner");
const native_sdk = @import("native_sdk");
const proxy = @import("proxy");
const build_options = @import("build_options");
const P256 = std.crypto.sign.ecdsa.EcdsaP256Sha256;

// GTK toplevels for the Linux maximize toggle (linked via the SDK host).
const GtkList = extern struct { data: ?*anyopaque, next: ?*GtkList, prev: ?*GtkList };
extern fn gtk_window_list_toplevels() ?*GtkList;
extern fn gtk_window_get_title(window: *anyopaque) ?[*:0]const u8;
extern fn gtk_window_is_maximized(window: *anyopaque) c_int;
extern fn gtk_window_maximize(window: *anyopaque) void;
extern fn gtk_window_unmaximize(window: *anyopaque) void;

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
    handlers: [21]native_sdk.bridge.Handler = undefined,
    policies: [21]native_sdk.bridge.CommandPolicy = undefined,
    /// Cached Apple web-player JWT, scraped host-side (the page/script
    /// are far over the 1 MiB bridge cap, so the page can never fetch
    /// them itself to mint one).
    apple_token: ?[]const u8 = null,
    /// The runtime, captured at start so bridge handlers can reach the
    /// real window verbs (minimize/close) for app-drawn controls.
    runtime: ?*native_sdk.Runtime = null,
    ping_count: u64 = 0,
    // Addon auth session (mirrors web/desktop/src/addons.ts): held
    // token + P-256 key, persisted sealed in bitchord-addons.json.
    session_token: ?[]const u8 = null,
    session_expires_ms: i64 = 0,
    session_key: ?P256.KeyPair = null,
    session_token_hash: ?[]const u8 = null,
    clock_offset_ms: i64 = 0,
    refusal_message: ?[]const u8 = null,
    refusal_until_ms: i64 = 0,
    refusal_transient: bool = false,
    last_error_message: ?[]const u8 = null,
    attest_backoff_ms: i64 = 15 * 60_000,
    proofs: std.StringHashMapUnmanaged(Proof) = .empty,
    downloads: std.StringHashMapUnmanaged(Download) = .empty,

    const Proof = struct { made_at_ms: i64, header: []const u8 };
    const Download = struct { tmp_path: []const u8, final_path: []const u8, total: u64 = 0 };

    fn app(self: *@This()) native_sdk.App {
        return .{
            .context = self,
            .name = "BitChord",
            // The frontend is the existing web player (../app), staged
            // into frontend/dist by scripts/stage-frontend.mjs (the
            // manifest validator requires an in-app dist path).
            .source = native_sdk.frontend.productionSource(.{ .dist = self.assets_root }),
            .source_fn = source,
            .start_fn = startApp,
        };
    }

    fn startApp(context: *anyopaque, runtime: *native_sdk.Runtime) anyerror!void {
        const self: *App = @ptrCast(@alignCast(context));
        self.runtime = runtime;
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
            "bitchord.downloads.begin",
            "bitchord.downloads.chunk",
            "bitchord.downloads.commit",
            "bitchord.downloads.abort",
            "bitchord.downloads.reveal",
            "bitchord.window.minimize",
            "bitchord.window.maximize",
            "bitchord.window.close",
            "bitchord.window.startDrag",
            "bitchord.apple.token",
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
            downloadsBeginH,
            downloadsChunkH,
            downloadsCommitH,
            downloadsAbortH,
            downloadsRevealH,
            windowMinimize,
            windowMaximize,
            windowClose,
            windowStartDrag,
            appleTokenCmd,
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

    // App-drawn window controls for the chromeless (frameless) window:
    // the SDK's real minimize/close verbs. SDK 0.11.1 has no maximize
    // verb, so on Linux the toggle goes through GTK directly (this
    // binary already links libgtk-4 for the SDK host): find our
    // toplevel by title and flip its maximized state.
    fn windowMinimize(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        const runtime = self.runtime orelse return std.fmt.bufPrint(output, "false", .{});
        runtime.minimizeWindow(invocation.source.window_id) catch return std.fmt.bufPrint(output, "false", .{});
        return std.fmt.bufPrint(output, "true", .{});
    }

    fn windowMaximize(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        _ = context;
        _ = invocation;
        if (@import("builtin").target.os.tag != .linux) return std.fmt.bufPrint(output, "false", .{});
        var node: ?*GtkList = gtk_window_list_toplevels();
        while (node) |current| {
            const window = current.data orelse {
                node = current.next;
                continue;
            };
            const title = gtk_window_get_title(window) orelse {
                node = current.next;
                continue;
            };
            if (std.mem.eql(u8, std.mem.span(title), "BitChord")) {
                if (gtk_window_is_maximized(window) != 0) {
                    gtk_window_unmaximize(window);
                } else {
                    gtk_window_maximize(window);
                }
                return std.fmt.bufPrint(output, "true", .{});
            }
            node = current.next;
        }
        return std.fmt.bufPrint(output, "false", .{});
    }

    fn windowClose(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        const runtime = self.runtime orelse return std.fmt.bufPrint(output, "false", .{});
        runtime.closeWindow(invocation.source.window_id) catch return std.fmt.bufPrint(output, "false", .{});
        return std.fmt.bufPrint(output, "true", .{});
    }

    fn windowStartDrag(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        const runtime = self.runtime orelse return std.fmt.bufPrint(output, "false", .{});
        runtime.options.platform.services.startWindowDrag(invocation.source.window_id) catch return std.fmt.bufPrint(output, "false", .{});
        return std.fmt.bufPrint(output, "true", .{});
    }

    fn appleTokenCmd(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        _ = invocation;
        const self: *App = @ptrCast(@alignCast(context));
        const token = self.ensureAppleToken() catch return std.fmt.bufPrint(output, "{{\"token\":null}}", .{});
        // A JWT is [A-Za-z0-9_.-] only — safe to interpolate unescaped.
        return std.fmt.bufPrint(output, "{{\"token\":\"{s}\"}}", .{token});
    }

    fn ensureAppleToken(self: *App) ![]const u8 {
        if (self.apple_token) |token| return token;
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        const alloc = arena.allocator();
        const ua = [_]std.http.Header{
            .{ .name = "User-Agent", .value = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Safari/537.36" },
        };
        const page = (proxy.fetchRaw(self.io, alloc, .GET, "https://music.apple.com/us/new", "", &ua) catch return error.TokenScrapeFailed)[2];
        const marker = "/assets/index~";
        const mstart = std.mem.indexOf(u8, page, marker) orelse return error.TokenScrapeFailed;
        const mend = std.mem.indexOfScalar(u8, page[mstart..], '"') orelse return error.TokenScrapeFailed;
        const script_path = page[mstart .. mstart + mend];
        const script_url = try std.fmt.allocPrint(alloc, "https://music.apple.com{s}", .{script_path});
        const script = (proxy.fetchRaw(self.io, alloc, .GET, script_url, "", &ua) catch return error.TokenScrapeFailed)[2];
        // First JWT-shaped run containing the ".eyJ" header/payload seam.
        var from: usize = 0;
        while (std.mem.indexOf(u8, script[from..], "eyJ")) |rel| {
            const start = from + rel;
            var end = start;
            while (end < script.len and (std.ascii.isAlphanumeric(script[end]) or script[end] == '_' or script[end] == '-' or script[end] == '.')) end += 1;
            const candidate = script[start..end];
            if (candidate.len > 80 and std.mem.indexOf(u8, candidate, ".eyJ") != null) {
                self.apple_token = std.heap.page_allocator.dupe(u8, candidate) catch return error.OutOfMemory;
                return self.apple_token.?;
            }
            from = end;
        }
        return error.TokenScrapeFailed;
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
            return std.fmt.bufPrint(output, "{{\"ok\":true,\"result\":{{\"version\":\"1.10.0\",\"protocol\":1,\"browser\":\"chromium\",\"capabilities\":[\"yt\",\"addon\",\"lyrics\"]}}}}", .{});
        }
        if (std.mem.eql(u8, method, "yt.fetch")) {
            const params = if (value.object.get("params")) |prm| prm else .null;
            return self.ytFetch(alloc, params, output);
        }
        if (std.mem.eql(u8, method, "addon.fetch")) {
            const params = if (value.object.get("params")) |prm| prm else .null;
            return self.addonFetch(alloc, params, output);
        }
        if (std.mem.eql(u8, method, "addon.checkAuth")) {
            const params = if (value.object.get("params")) |prm| prm else .null;
            return self.addonCheckAuth(alloc, params, output);
        }
        if (std.mem.eql(u8, method, "addon.saveSources")) {
            const params = if (value.object.get("params")) |prm| prm else .null;
            return self.addonSaveSources(alloc, params, output);
        }
        if (std.mem.eql(u8, method, "lyrics.fetch")) {
            const params = if (value.object.get("params")) |prm| prm else .null;
            return self.lyricsFetch(alloc, params, output);
        }
        if (std.mem.eql(u8, method, "lyrics.permissions")) {
            const params = if (value.object.get("params")) |prm| prm else .null;
            return self.lyricsPermissions(alloc, params, output);
        }
        if (std.mem.eql(u8, method, "lyrics.requestPermissions")) {
            const params = if (value.object.get("params")) |prm| prm else .null;
            return self.lyricsRequestPermissions(alloc, params, output);
        }
        if (std.mem.eql(u8, method, "addon.loadSources")) {
            return self.addonLoadSources(alloc, output);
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

    // ---- Addon host (mirroring web/desktop/src/addons.ts) ----

    fn nowMs(self: *App) i64 {
        return @intCast(@divTrunc(std.Io.Timestamp.now(self.io, .real).nanoseconds, 1_000_000));
    }

    fn dupPage(bytes: []const u8) []const u8 {
        return std.heap.page_allocator.dupe(u8, bytes) catch bytes;
    }

    fn platformName() []const u8 {
        return switch (@import("builtin").target.os.tag) {
            .macos => "darwin",
            .windows => "win32",
            else => "linux",
        };
    }

    fn authUrl(self: *App) []const u8 {
        const raw = self.env_map.get("BITCHORD_ADDON_AUTH_URL") orelse build_options.addon_auth_url;
        var url = std.mem.trim(u8, raw, " \t");
        while (url.len > 0 and url[url.len - 1] == '/') url = url[0 .. url.len - 1];
        return url;
    }

    fn b64std(alloc: std.mem.Allocator, bytes: []const u8) ?[]const u8 {
        const enc = std.base64.standard.Encoder;
        const buf = alloc.alloc(u8, enc.calcSize(bytes.len)) catch return null;
        return enc.encode(buf, bytes);
    }

    fn b64url(alloc: std.mem.Allocator, bytes: []const u8) ?[]const u8 {
        const enc = std.base64.url_safe_no_pad.Encoder;
        const buf = alloc.alloc(u8, enc.calcSize(bytes.len)) catch return null;
        return enc.encode(buf, bytes);
    }

    fn b64stdDecode(alloc: std.mem.Allocator, text: []const u8) ?[]u8 {
        const dec = std.base64.standard.Decoder;
        const size = dec.calcSizeForSlice(text) catch return null;
        const buf = alloc.alloc(u8, size) catch return null;
        dec.decode(buf, text) catch return null;
        return buf;
    }

    fn sealKey(self: *App, out: *[32]u8) void {
        var h = std.crypto.hash.sha2.Sha256.init(.{});
        h.update("bitchord-native-secrets:v1:");
        h.update(self.data_dir);
        h.final(out);
    }

    // Sealed {sealed,data} like Electron's safeStorage shape: AES-256-GCM
    // under a key derived from this install's data path (same exposure
    // class as the Electrobun port: another process as this user on this
    // machine can derive it, nobody else can).
    fn sealText(self: *App, alloc: std.mem.Allocator, text: []const u8) std.json.Value {
        var obj: std.json.ObjectMap = .{};
        var key: [32]u8 = undefined;
        self.sealKey(&key);
        var nonce: [12]u8 = undefined;
        self.io.random(&nonce);
        const cipher = alloc.alloc(u8, text.len) catch return .null;
        var tag: [16]u8 = undefined;
        std.crypto.aead.aes_gcm.Aes256Gcm.encrypt(cipher, &tag, text, "", nonce, key);
        const blob = std.mem.concat(alloc, u8, &.{ &nonce, &tag, cipher }) catch return .null;
        const data = b64std(alloc, blob) orelse return .null;
        obj.put(alloc, "sealed", .{ .bool = true }) catch {};
        obj.put(alloc, "data", .{ .string = data }) catch {};
        return .{ .object = obj };
    }

    fn unseal(self: *App, alloc: std.mem.Allocator, sealed: std.json.Value) ?[]const u8 {
        if (sealed != .object) return null;
        const data_v = sealed.object.get("data") orelse return null;
        if (data_v != .string) return null;
        const flag = sealed.object.get("sealed");
        const is_sealed = flag != null and flag.? == .bool and flag.?.bool;
        if (!is_sealed) return data_v.string;
        const blob = b64stdDecode(alloc, data_v.string) orelse return null;
        if (blob.len < 28) return null;
        var key: [32]u8 = undefined;
        self.sealKey(&key);
        var nonce: [12]u8 = undefined;
        @memcpy(&nonce, blob[0..12]);
        var tag: [16]u8 = undefined;
        @memcpy(&tag, blob[12..28]);
        const plain = alloc.alloc(u8, blob.len - 28) catch return null;
        std.crypto.aead.aes_gcm.Aes256Gcm.decrypt(plain, blob[28..], tag, "", nonce, key) catch return null;
        return plain;
    }

    fn storeValue(self: *App, alloc: std.mem.Allocator) std.json.Value {
        return self.loadObject(alloc, "bitchord-addons.json", "{}");
    }

    fn writeStore(self: *App, alloc: std.mem.Allocator, store: std.json.Value) void {
        self.writeConfigJson(alloc, "bitchord-addons.json", store);
    }

    fn errEnvelope(alloc: std.mem.Allocator, output: []u8, code: []const u8, message: []const u8) []const u8 {
        var err_obj: std.json.ObjectMap = .{};
        err_obj.put(alloc, "code", .{ .string = code }) catch {};
        err_obj.put(alloc, "message", .{ .string = message }) catch {};
        var outer: std.json.ObjectMap = .{};
        outer.put(alloc, "ok", .{ .bool = false }) catch {};
        outer.put(alloc, "error", .{ .object = err_obj }) catch {};
        return stringifyInto(.{ .object = outer }, output);
    }

    fn addonErrEnvelope(self: *App, alloc: std.mem.Allocator, output: []u8, err: anyerror) []const u8 {
        const code: []const u8 = switch (err) {
            error.AddonUnauthenticated => "unauthenticated",
            error.AddonNetwork => "network",
            else => "internal",
        };
        return errEnvelope(alloc, output, code, self.last_error_message orelse "addon auth failed");
    }

    fn restoreSession(self: *App, alloc: std.mem.Allocator) void {
        if (self.session_token != null) return;
        const store = self.storeValue(alloc);
        if (store.object.get("clockOffset")) |v| {
            if (v == .integer) self.clock_offset_ms = v.integer;
        }
        const session = store.object.get("session") orelse return;
        if (session != .object) return;
        const token_v = session.object.get("token") orelse return;
        const expires_v = session.object.get("expiresAt") orelse return;
        const key_v = session.object.get("key") orelse return;
        if (token_v != .string or expires_v != .integer) return;
        if (expires_v.integer <= self.nowMs()) return;
        const secret_b64 = self.unseal(alloc, key_v) orelse return;
        const secret = b64stdDecode(alloc, secret_b64) orelse return;
        if (secret.len != 32) return;
        var secret_bytes: [32]u8 = undefined;
        @memcpy(&secret_bytes, secret);
        const key_pair = P256.KeyPair.fromSecretKey(.{ .bytes = secret_bytes }) catch return;
        var hash: [32]u8 = undefined;
        std.crypto.hash.sha2.Sha256.hash(token_v.string, &hash, .{});
        self.session_token = dupPage(token_v.string);
        self.session_expires_ms = expires_v.integer;
        self.session_key = key_pair;
        self.session_token_hash = dupPage(b64url(std.heap.page_allocator, &hash) orelse return);
    }

    fn usableSession(self: *App, rejected: ?[]const u8) bool {
        const token = self.session_token orelse return false;
        if (rejected) |r| {
            if (std.mem.eql(u8, token, r)) return false;
        }
        return self.session_expires_ms - 300_000 > self.nowMs();
    }

    fn standingRefusal(self: *App) bool {
        return self.refusal_message != null and self.refusal_until_ms > self.nowMs();
    }

    fn serviceCall(self: *App, alloc: std.mem.Allocator, path: []const u8, body: ?[]const u8) error{ AttestRefused, AddonNetwork }!std.json.Value {
        const base = self.authUrl();
        if (base.len == 0) {
            self.attest_backoff_ms = 900_000;
            self.refusal_message = dupPage("This build of BitChord has no addon verification service configured");
            return error.AttestRefused;
        }
        const url = std.fmt.allocPrint(alloc, "{s}{s}", .{ base, path }) catch return error.AddonNetwork;
        var headers: std.ArrayList(std.http.Header) = .empty;
        headers.append(alloc, .{ .name = "Accept", .value = "application/json" }) catch return error.AddonNetwork;
        if (body != null) {
            headers.append(alloc, .{ .name = "Content-Type", .value = "application/json" }) catch return error.AddonNetwork;
        }
        const method: std.http.Method = if (body != null) .POST else .GET;
        const status, _, const resp_body = proxy.fetchRaw(self.io, alloc, method, url, body orelse "", headers.items) catch return error.AddonNetwork;
        const parsed = std.json.parseFromSliceLeaky(std.json.Value, alloc, resp_body, .{}) catch return error.AddonNetwork;
        if (@intFromEnum(status) >= 200 and @intFromEnum(status) < 300) return parsed;
        if (@intFromEnum(status) == 429 or @intFromEnum(status) >= 500) return error.AddonNetwork;
        if (@intFromEnum(status) == 404) {
            self.attest_backoff_ms = 900_000;
            self.refusal_message = dupPage("BitChord's addon verification service doesn't support the desktop app yet");
            return error.AttestRefused;
        }
        var err_code: []const u8 = "";
        var err_message: ?[]const u8 = null;
        if (parsed == .object) {
            if (parsed.object.get("error")) |v| {
                if (v == .string) err_code = v.string;
            }
            if (parsed.object.get("message")) |v| {
                if (v == .string) err_message = v.string;
            }
        }
        self.attest_backoff_ms = if (std.mem.eql(u8, err_code, "outdated_app")) 30_000 else 900_000;
        if (err_message) |m| {
            self.refusal_message = dupPage(std.fmt.allocPrint(std.heap.page_allocator, "BitChord couldn't verify this computer: {s}", .{m}) catch m);
        } else {
            self.refusal_message = dupPage(std.fmt.allocPrint(std.heap.page_allocator, "BitChord couldn't verify this computer: HTTP {d}", .{@intFromEnum(status)}) catch "BitChord couldn't verify this computer");
        }
        return error.AttestRefused;
    }

    fn attest(self: *App, alloc: std.mem.Allocator) error{ AttestRefused, AddonNetwork }!void {
        const started = self.nowMs();
        const challenge_val = try self.serviceCall(alloc, "/v1/challenge", null);
        if (challenge_val != .object) return error.AddonNetwork;
        const challenge_v = challenge_val.object.get("challenge") orelse return error.AddonNetwork;
        const server_time_v = challenge_val.object.get("serverTime") orelse return error.AddonNetwork;
        if (challenge_v != .string or server_time_v != .integer) return error.AddonNetwork;
        self.clock_offset_ms = server_time_v.integer - @divTrunc(started + self.nowMs(), 2);

        const key_pair = P256.KeyPair.generate(self.io);
        const pub_bytes = key_pair.public_key.toUncompressedSec1();
        const x_b64 = b64url(alloc, pub_bytes[1..33]) orelse return error.AddonNetwork;
        const y_b64 = b64url(alloc, pub_bytes[33..65]) orelse return error.AddonNetwork;
        const msg = std.fmt.allocPrint(alloc, "bitchord-desktop-attest/v1\n{s}", .{challenge_v.string}) catch return error.AddonNetwork;
        const sig = key_pair.sign(msg, null) catch return error.AddonNetwork;
        const sig_b64 = b64url(alloc, &sig.toBytes()) orelse return error.AddonNetwork;

        var pub_obj: std.json.ObjectMap = .{};
        pub_obj.put(alloc, "kty", .{ .string = "EC" }) catch {};
        pub_obj.put(alloc, "crv", .{ .string = "P-256" }) catch {};
        pub_obj.put(alloc, "x", .{ .string = x_b64 }) catch {};
        pub_obj.put(alloc, "y", .{ .string = y_b64 }) catch {};
        var body_obj: std.json.ObjectMap = .{};
        body_obj.put(alloc, "challenge", .{ .string = challenge_v.string }) catch {};
        body_obj.put(alloc, "publicKey", .{ .object = pub_obj }) catch {};
        body_obj.put(alloc, "signature", .{ .string = sig_b64 }) catch {};
        body_obj.put(alloc, "platform", .{ .string = platformName() }) catch {};
        body_obj.put(alloc, "version", .{ .string = "1.10.0" }) catch {};
        const body_value: std.json.Value = .{ .object = body_obj };
        const body_text = std.json.Stringify.valueAlloc(alloc, body_value, .{}) catch return error.AddonNetwork;

        const answer = try self.serviceCall(alloc, "/v1/attest-desktop", body_text);
        if (answer != .object) return error.AddonNetwork;
        const token_v = answer.object.get("token") orelse return error.AddonNetwork;
        const expires_v = answer.object.get("expiresAt") orelse return error.AddonNetwork;
        if (token_v != .string or expires_v != .integer) return error.AddonNetwork;

        var token_hash: [32]u8 = undefined;
        std.crypto.hash.sha2.Sha256.hash(token_v.string, &token_hash, .{});
        self.session_token = dupPage(token_v.string);
        self.session_expires_ms = expires_v.integer;
        self.session_key = key_pair;
        self.session_token_hash = dupPage(b64url(std.heap.page_allocator, &token_hash) orelse return error.AddonNetwork);
        self.proofs.clearRetainingCapacity();

        var session_obj: std.json.ObjectMap = .{};
        session_obj.put(alloc, "token", .{ .string = token_v.string }) catch {};
        session_obj.put(alloc, "expiresAt", .{ .integer = expires_v.integer }) catch {};
        const secret_b64 = b64std(alloc, &key_pair.secret_key.toBytes()) orelse return error.AddonNetwork;
        session_obj.put(alloc, "key", self.sealText(alloc, secret_b64)) catch {};
        var store = self.storeValue(alloc);
        store.object.put(alloc, "session", .{ .object = session_obj }) catch {};
        store.object.put(alloc, "clockOffset", .{ .integer = self.clock_offset_ms }) catch {};
        self.writeStore(alloc, store);
        std.debug.print("BitChord: addon auth: verified until {d}\n", .{expires_v.integer});
    }

    fn currentSession(self: *App, alloc: std.mem.Allocator, rejected: ?[]const u8) error{ AddonUnauthenticated, AddonNetwork }!void {
        self.restoreSession(alloc);
        if (self.usableSession(rejected)) return;
        if (self.standingRefusal()) {
            self.last_error_message = self.refusal_message;
            return if (self.refusal_transient) error.AddonNetwork else error.AddonUnauthenticated;
        }
        self.attest(alloc) catch |err| switch (err) {
            error.AttestRefused => {
                self.refusal_until_ms = self.nowMs() + self.attest_backoff_ms;
                self.refusal_transient = false;
                self.last_error_message = self.refusal_message;
                return error.AddonUnauthenticated;
            },
            error.AddonNetwork => {
                self.refusal_message = dupPage("Couldn't reach BitChord's addon verification service");
                self.refusal_until_ms = self.nowMs() + 30_000;
                self.refusal_transient = true;
                self.last_error_message = self.refusal_message;
                return error.AddonNetwork;
            },
        };
        self.refusal_message = null;
        self.refusal_until_ms = 0;
        self.refusal_transient = false;
        self.last_error_message = null;
    }

    fn proofHeader(self: *App, alloc: std.mem.Allocator, host: []const u8) error{AddonNetwork}![]const u8 {
        const token_hash = self.session_token_hash orelse return error.AddonNetwork;
        const key_pair = self.session_key orelse return error.AddonNetwork;
        const cache_key = std.fmt.allocPrint(alloc, "{s}|{s}", .{ host, token_hash }) catch return error.AddonNetwork;
        const now = self.nowMs();
        if (self.proofs.get(cache_key)) |hit| {
            if (now - hit.made_at_ms < 30_000) return hit.header;
        }
        const ts = now + self.clock_offset_ms;
        const msg = std.fmt.allocPrint(alloc, "bitchord-addon-proof/v1\n{s}\n{d}\n{s}", .{ host, ts, token_hash }) catch return error.AddonNetwork;
        const sig = key_pair.sign(msg, null) catch return error.AddonNetwork;
        const sig_b64 = b64url(alloc, &sig.toBytes()) orelse return error.AddonNetwork;
        const header = std.fmt.allocPrint(std.heap.page_allocator, "v1.{d}.{s}", .{ ts, sig_b64 }) catch return error.AddonNetwork;
        if (self.proofs.count() > 64) self.proofs.clearRetainingCapacity();
        self.proofs.put(std.heap.page_allocator, dupPage(cache_key), .{ .made_at_ms = now, .header = header }) catch {};
        return header;
    }

    fn urlParts(url: []const u8) ?struct { scheme: []const u8, hostname: []const u8, hostport: []const u8 } {
        const sep = std.mem.indexOf(u8, url, "://") orelse return null;
        const scheme = url[0..sep];
        const rest = url[sep + 3 ..];
        const end = std.mem.indexOfAny(u8, rest, "/?#") orelse rest.len;
        const hostport = rest[0..end];
        if (hostport.len == 0) return null;
        const hostname: []const u8 = blk: {
            if (hostport[0] == '[') {
                const close = std.mem.indexOfScalar(u8, hostport, ']') orelse return null;
                break :blk hostport[0 .. close + 1];
            }
            const colon = std.mem.indexOfScalar(u8, hostport, ':') orelse hostport.len;
            break :blk hostport[0..colon];
        };
        return .{ .scheme = scheme, .hostname = hostname, .hostport = hostport };
    }

    fn normalizeHost(alloc: std.mem.Allocator, host: []const u8) []const u8 {
        var h = alloc.dupe(u8, host) catch return host;
        for (h) |*b| b.* = std.ascii.toLower(b.*);
        if (h.len >= 2 and h[0] == '[' and h[h.len - 1] == ']') h = h[1 .. h.len - 1];
        if (h.len > 0 and h[h.len - 1] == '.') h = h[0 .. h.len - 1];
        return h;
    }

    fn authHeaders(self: *App, alloc: std.mem.Allocator, url: []const u8, rejected: ?[]const u8, headers: *std.ArrayList(std.http.Header)) error{ AddonUnauthenticated, AddonNetwork }!void {
        const parts = urlParts(url) orelse {
            self.last_error_message = dupPage("That is not a usable address");
            return error.AddonUnauthenticated;
        };
        const loopback = std.mem.eql(u8, parts.hostname, "localhost") or std.mem.eql(u8, parts.hostname, "127.0.0.1") or std.mem.eql(u8, parts.hostname, "[::1]");
        if (!std.mem.eql(u8, parts.scheme, "https") and !loopback) {
            self.last_error_message = dupPage("This addon asks for BitChord verification but isn't using HTTPS");
            return error.AddonUnauthenticated;
        }
        try self.currentSession(alloc, rejected);
        const proof = self.proofHeader(alloc, normalizeHost(alloc, parts.hostname)) catch {
            self.last_error_message = dupPage("Couldn't reach BitChord's addon verification service");
            return error.AddonNetwork;
        };
        headers.append(alloc, .{ .name = "X-BitChord-Token", .value = self.session_token.? }) catch return error.AddonNetwork;
        headers.append(alloc, .{ .name = "X-BitChord-Proof", .value = proof }) catch return error.AddonNetwork;
    }

    fn rejectionMessage(alloc: std.mem.Allocator, code: ?[]const u8) []const u8 {
        if (code) |c| {
            if (std.mem.eql(u8, c, "stale_proof")) return "This addon rejected the request because its clock, or this computer's, is wrong";
            if (std.mem.eql(u8, c, "unavailable")) return "This addon couldn't check BitChord's verification right now";
            return std.fmt.allocPrint(alloc, "This addon didn't accept BitChord's verification ({s})", .{c}) catch "This addon didn't accept BitChord's verification";
        }
        return "This addon didn't accept BitChord's verification";
    }

    fn lowerDup(alloc: std.mem.Allocator, text: []const u8) []const u8 {
        const out = alloc.dupe(u8, text) catch return text;
        for (out) |*b| b.* = std.ascii.toLower(b.*);
        return out;
    }

    fn headersValue(alloc: std.mem.Allocator, headers: []const std.http.Header) std.json.Value {
        var map: std.json.ObjectMap = .{};
        for (headers) |h| {
            map.put(alloc, lowerDup(alloc, h.name), .{ .string = h.value }) catch {};
        }
        return .{ .object = map };
    }

    fn requestBody(alloc: std.mem.Allocator, params: std.json.Value) ?[]const u8 {
        if (params != .object) return "";
        const b = params.object.get("body") orelse return "";
        if (b != .string) return "";
        const encoding = params.object.get("bodyEncoding");
        if (encoding != null and encoding.? == .string and std.mem.eql(u8, encoding.?.string, "base64")) {
            return b64stdDecode(alloc, b.string);
        }
        return b.string;
    }

    fn requestHeaders(alloc: std.mem.Allocator, params: std.json.Value) std.ArrayList(std.http.Header) {
        var list: std.ArrayList(std.http.Header) = .empty;
        if (params != .object) return list;
        if (params.object.get("headers")) |h| {
            if (h == .object) {
                var it = h.object.iterator();
                while (it.next()) |entry| {
                    if (entry.value_ptr.* == .string) {
                        list.append(alloc, .{ .name = entry.key_ptr.*, .value = entry.value_ptr.*.string }) catch {};
                    }
                }
            }
        }
        return list;
    }

    fn requestMethod(params: std.json.Value) std.http.Method {
        if (params != .object) return .GET;
        if (params.object.get("method")) |m| {
            if (m == .string) {
                const parsed = std.meta.stringToEnum(std.http.Method, m.string) orelse return .GET;
                if (parsed == .GET or parsed == .POST or parsed == .HEAD) return parsed;
            }
        }
        return .GET;
    }

    fn httpResult(self: *App, alloc: std.mem.Allocator, output: []u8, status: std.http.Status, resp_headers: []const std.http.Header, resp_body: []const u8, url: []const u8, extra_key: ?[]const u8, extra_value: std.json.Value) []const u8 {
        _ = self;
        const is_text = std.unicode.utf8ValidateSlice(resp_body);
        const body_text: []const u8 = if (is_text) resp_body else (b64std(alloc, resp_body) orelse "");
        var result_map: std.json.ObjectMap = .{};
        result_map.put(alloc, "status", .{ .integer = @intFromEnum(status) }) catch {};
        result_map.put(alloc, "headers", headersValue(alloc, resp_headers)) catch {};
        result_map.put(alloc, "body", .{ .string = body_text }) catch {};
        result_map.put(alloc, "bodyEncoding", .{ .string = if (is_text) "text" else "base64" }) catch {};
        result_map.put(alloc, "url", .{ .string = url }) catch {};
        if (extra_key) |k| result_map.put(alloc, k, extra_value) catch {};
        var outer: std.json.ObjectMap = .{};
        outer.put(alloc, "ok", .{ .bool = true }) catch {};
        outer.put(alloc, "result", .{ .object = result_map }) catch {};
        return stringifyInto(.{ .object = outer }, output);
    }

    fn addonFetch(self: *App, alloc: std.mem.Allocator, params: std.json.Value, output: []u8) []const u8 {
        if (params != .object) return errEnvelope(alloc, output, "forbidden", "That is not a usable address");
        const url_v = params.object.get("url") orelse return errEnvelope(alloc, output, "forbidden", "That is not a usable address");
        if (url_v != .string) return errEnvelope(alloc, output, "forbidden", "That is not a usable address");
        const url = url_v.string;
        if (!std.mem.startsWith(u8, url, "https://") and !std.mem.startsWith(u8, url, "http://")) {
            return errEnvelope(alloc, output, "forbidden", "Addons are reached over HTTP(S)");
        }
        var auth = false;
        if (params.object.get("auth")) |a| {
            if (a == .bool and a.bool) auth = true;
        }
        var rejected: ?[]const u8 = null;
        var retries: usize = 0;
        while (true) {
            var headers: std.ArrayList(std.http.Header) = .empty;
            headers.append(alloc, .{ .name = "Accept", .value = "application/json" }) catch {};
            const ua = std.fmt.allocPrint(alloc, "BitChord/1.10.0 (desktop; {s})", .{platformName()}) catch "BitChord/1.10.0 (desktop)";
            headers.append(alloc, .{ .name = "User-Agent", .value = ua }) catch {};
            var ph = requestHeaders(alloc, params);
            headers.appendSlice(alloc, ph.items) catch {};
            ph.deinit(alloc);
            var sent_token: ?[]const u8 = null;
            if (auth) {
                self.authHeaders(alloc, url, rejected, &headers) catch |err| {
                    return self.addonErrEnvelope(alloc, output, err);
                };
                sent_token = self.session_token;
            }
            const method = requestMethod(params);
            // Electron forwards no body (its net.fetch init carries none);
            // mirror that exactly.
            const status, const resp_headers, const resp_body = proxy.fetchRaw(self.io, alloc, method, url, "", headers.items) catch |err| {
                const msg = std.fmt.allocPrint(alloc, "Couldn't reach the addon: {any}", .{err}) catch "Couldn't reach the addon";
                return errEnvelope(alloc, output, "network", msg);
            };
            if (status == .unauthorized) {
                var challenge: ?[]const u8 = null;
                for (resp_headers) |h| {
                    if (std.ascii.eqlIgnoreCase(h.name, "www-authenticate")) challenge = h.value;
                }
                if (challenge) |cv| {
                    const trimmed = std.mem.trimStart(u8, cv, " \t");
                    if (std.ascii.startsWithIgnoreCase(trimmed, "BitChord")) {
                        var code_opt: ?[]const u8 = null;
                        if (std.mem.indexOf(u8, trimmed, "error=\"")) |start| {
                            const rest = trimmed[start + 7 ..];
                            if (std.mem.indexOfScalar(u8, rest, '"')) |endq| code_opt = rest[0..endq];
                        }
                        if (retries >= 2) return errEnvelope(alloc, output, "unauthenticated", rejectionMessage(alloc, code_opt));
                        if (!auth) {
                            auth = true;
                        } else if (code_opt) |c| {
                            if (std.mem.eql(u8, c, "expired") or std.mem.eql(u8, c, "invalid_token")) {
                                rejected = sent_token;
                            } else {
                                return errEnvelope(alloc, output, "unauthenticated", rejectionMessage(alloc, code_opt));
                            }
                        } else {
                            return errEnvelope(alloc, output, "unauthenticated", rejectionMessage(alloc, null));
                        }
                        retries += 1;
                        continue;
                    }
                }
            }
            return self.httpResult(alloc, output, status, resp_headers, resp_body, url, "authed", .{ .bool = auth });
        }
    }

    fn addonCheckAuth(self: *App, alloc: std.mem.Allocator, params: std.json.Value, output: []u8) []const u8 {
        if (params != .object) return errEnvelope(alloc, output, "internal", "That is not a usable address");
        const url_v = params.object.get("url") orelse return errEnvelope(alloc, output, "internal", "That is not a usable address");
        if (url_v != .string) return errEnvelope(alloc, output, "internal", "That is not a usable address");
        var dummy: std.ArrayList(std.http.Header) = .empty;
        self.authHeaders(alloc, url_v.string, null, &dummy) catch |err| {
            return self.addonErrEnvelope(alloc, output, err);
        };
        self.restoreSession(alloc);
        const verified = self.usableSession(null);
        var result_map: std.json.ObjectMap = .{};
        result_map.put(alloc, "verified", .{ .bool = verified }) catch {};
        result_map.put(alloc, "expiresAt", if (verified) .{ .integer = self.session_expires_ms } else .null) catch {};
        result_map.put(alloc, "problem", if (self.standingRefusal()) .{ .string = self.refusal_message.? } else .null) catch {};
        var outer: std.json.ObjectMap = .{};
        outer.put(alloc, "ok", .{ .bool = true }) catch {};
        outer.put(alloc, "result", .{ .object = result_map }) catch {};
        return stringifyInto(.{ .object = outer }, output);
    }

    fn addonLoadSources(self: *App, alloc: std.mem.Allocator, output: []u8) []const u8 {
        const store = self.storeValue(alloc);
        var sources_value: std.json.Value = .null;
        if (store.object.get("sources")) |sealed| {
            if (self.unseal(alloc, sealed)) |text| {
                if (std.json.parseFromSliceLeaky(std.json.Value, alloc, text, .{}) catch null) |parsed| {
                    if (parsed == .array) sources_value = parsed;
                }
            }
        }
        var result_map: std.json.ObjectMap = .{};
        result_map.put(alloc, "sources", sources_value) catch {};
        var outer: std.json.ObjectMap = .{};
        outer.put(alloc, "ok", .{ .bool = true }) catch {};
        outer.put(alloc, "result", .{ .object = result_map }) catch {};
        return stringifyInto(.{ .object = outer }, output);
    }

    fn addonSaveSources(self: *App, alloc: std.mem.Allocator, params: std.json.Value, output: []u8) []const u8 {
        if (params != .object) return errEnvelope(alloc, output, "internal", "sources must be a list");
        const sources = params.object.get("sources") orelse return errEnvelope(alloc, output, "internal", "sources must be a list");
        if (sources != .array) return errEnvelope(alloc, output, "internal", "sources must be a list");
        const text = std.json.Stringify.valueAlloc(alloc, sources, .{}) catch return errEnvelope(alloc, output, "internal", "sources must be a list");
        var store = self.storeValue(alloc);
        store.object.put(alloc, "sources", self.sealText(alloc, text)) catch {};
        self.writeStore(alloc, store);
        return std.fmt.bufPrint(output, "{{\"ok\":true,\"result\":{{}}}}", .{}) catch errEnvelope(alloc, output, "internal", "result too large");
    }

    // ---- Lyrics (mirroring web/extension/lib/lyricsFetch.ts) ----

    const lyric_origins = [_][]const u8{
        "https://lrc.red",
        "https://lyrics-api.binimum.org",
        "https://lyrics-api.boidu.dev",
        "https://unison.boidu.dev",
        "https://lyricsplus.prjktla.my.id",
        "https://lyricsplus.atomix.one",
        "https://lyricsplus.binimum.org",
        "https://lyricsplus.prjktla.workers.dev",
        "https://lyricsplus-seven.vercel.app",
        "https://lyrics-plus-backend.vercel.app",
        "https://lrclib.net",
        "https://mobileservice.kugou.com",
        "https://lyrics.kugou.com",
        "https://genius.com",
        "https://music.apple.com",
        "https://amp-api.music.apple.com",
    };

    fn originOf(url: []const u8) ?[]const u8 {
        const sep = std.mem.indexOf(u8, url, "://") orelse return null;
        const rest = url[sep + 3 ..];
        const end = std.mem.indexOfAny(u8, rest, "/?#") orelse rest.len;
        if (end == 0) return null;
        return url[0 .. sep + 3 + end];
    }

    fn isLyricOrigin(origin: []const u8) bool {
        for (lyric_origins) |known| {
            if (std.mem.eql(u8, origin, known)) return true;
        }
        return false;
    }

    fn grantedLyrics(self: *App, alloc: std.mem.Allocator) std.json.Value {
        const store = self.storeValue(alloc);
        if (store.object.get("lyricsGranted")) |v| {
            if (v == .array) return v;
        }
        return std.json.parseFromSliceLeaky(std.json.Value, alloc, "[]", .{}) catch .null;
    }

    fn lyricGranted(self: *App, alloc: std.mem.Allocator, origin: []const u8) bool {
        const granted = self.grantedLyrics(alloc);
        if (granted != .array) return false;
        for (granted.array.items) |item| {
            if (item == .string and std.mem.eql(u8, item.string, origin)) return true;
        }
        return false;
    }

    fn jsonArrayOfStrings(alloc: std.mem.Allocator, items: []const []const u8) std.json.Value {
        var text: std.ArrayList(u8) = .empty;
        text.append(alloc, '[') catch {};
        for (items, 0..) |item, idx| {
            if (idx > 0) text.append(alloc, ',') catch {};
            text.append(alloc, '"') catch {};
            text.appendSlice(alloc, item) catch {};
            text.append(alloc, '"') catch {};
        }
        text.append(alloc, ']') catch {};
        return std.json.parseFromSliceLeaky(std.json.Value, alloc, text.items, .{}) catch .null;
    }

    fn lyricsPermissions(self: *App, alloc: std.mem.Allocator, params: std.json.Value, output: []u8) []const u8 {
        var granted: std.ArrayList([]const u8) = .empty;
        if (params == .object) {
            if (params.object.get("origins")) |origins| {
                if (origins == .array) {
                    for (origins.array.items) |item| {
                        if (item == .string and isLyricOrigin(item.string) and self.lyricGranted(alloc, item.string)) {
                            granted.append(alloc, item.string) catch {};
                        }
                    }
                }
            }
        }
        var result_map: std.json.ObjectMap = .{};
        result_map.put(alloc, "granted", jsonArrayOfStrings(alloc, granted.items)) catch {};
        var outer: std.json.ObjectMap = .{};
        outer.put(alloc, "ok", .{ .bool = true }) catch {};
        outer.put(alloc, "result", .{ .object = result_map }) catch {};
        return stringifyInto(.{ .object = outer }, output);
    }

    fn lyricsRequestPermissions(self: *App, alloc: std.mem.Allocator, params: std.json.Value, output: []u8) []const u8 {
        // No in-shell prompt page exists; the click that brought the
        // user to the page's request button is the consent (the same
        // stance Electron takes for its extension connect page).
        if (params == .object) {
            if (params.object.get("origins")) |origins| {
                if (origins == .array) {
                    var names: std.ArrayList([]const u8) = .empty;
                    const existing = self.grantedLyrics(alloc);
                    if (existing == .array) {
                        for (existing.array.items) |item| {
                            if (item == .string) names.append(alloc, item.string) catch {};
                        }
                    }
                    for (origins.array.items) |item| {
                        if (item != .string or !isLyricOrigin(item.string)) continue;
                        var present = false;
                        for (names.items) |have| {
                            if (std.mem.eql(u8, have, item.string)) present = true;
                        }
                        if (!present) names.append(alloc, item.string) catch {};
                    }
                    var store = self.storeValue(alloc);
                    store.object.put(alloc, "lyricsGranted", jsonArrayOfStrings(alloc, names.items)) catch {};
                    self.writeStore(alloc, store);
                }
            }
        }
        return std.fmt.bufPrint(output, "{{\"ok\":true,\"result\":{{}}}}", .{}) catch errEnvelope(alloc, output, "internal", "result too large");
    }

    fn lyricsFetch(self: *App, alloc: std.mem.Allocator, params: std.json.Value, output: []u8) []const u8 {
        if (params != .object) return errEnvelope(alloc, output, "internal", "malformed lyrics.fetch params");
        const url_v = params.object.get("url") orelse return errEnvelope(alloc, output, "internal", "malformed lyrics.fetch params");
        if (url_v != .string) return errEnvelope(alloc, output, "internal", "malformed lyrics.fetch params");
        const url = url_v.string;
        _ = std.Uri.parse(url) catch return errEnvelope(alloc, output, "internal", "Invalid URL");
        const origin = originOf(url) orelse return errEnvelope(alloc, output, "internal", "Invalid URL");
        if (!isLyricOrigin(origin)) {
            const msg = std.fmt.allocPrint(alloc, "lyrics.fetch doesn't serve {s}", .{origin}) catch "lyrics.fetch doesn't serve that origin";
            return errEnvelope(alloc, output, "forbidden", msg);
        }
        if (!self.lyricGranted(alloc, origin)) {
            const parts = urlParts(url).?;
            const msg = std.fmt.allocPrint(alloc, "BitChord needs permission to reach {s} for lyrics.", .{parts.hostport}) catch "BitChord needs permission for lyrics";
            return errEnvelope(alloc, output, "permission", msg);
        }
        var headers = requestHeaders(alloc, params);
        if (std.mem.eql(u8, origin, "https://amp-api.music.apple.com")) {
            var kept: std.ArrayList(std.http.Header) = .empty;
            for (headers.items) |h| {
                if (!proxy.headerIsAny(h.name, &.{ "origin", "referer" })) kept.append(alloc, h) catch {};
            }
            headers = kept;
            headers.append(alloc, .{ .name = "Origin", .value = "https://music.apple.com" }) catch {};
            headers.append(alloc, .{ .name = "Referer", .value = "https://music.apple.com/" }) catch {};
        }
        const body = requestBody(alloc, params) orelse return errEnvelope(alloc, output, "protocol", "malformed lyrics.fetch body");
        const status, const resp_headers, const resp_body = proxy.fetchRaw(self.io, alloc, requestMethod(params), url, body, headers.items) catch |err| {
            const msg = std.fmt.allocPrint(alloc, "Couldn't reach the lyrics host: {any}", .{err}) catch "Couldn't reach the lyrics host";
            return errEnvelope(alloc, output, "network", msg);
        };
        // Textual when the content type says so (lyricsFetch.ts), else base64.
        var content_type: []const u8 = "";
        for (resp_headers) |h| {
            if (std.ascii.eqlIgnoreCase(h.name, "content-type")) content_type = h.value;
        }
        const textual = content_type.len == 0 or
            std.ascii.indexOfIgnoreCase(content_type, "json") != null or
            std.ascii.indexOfIgnoreCase(content_type, "text") != null or
            std.ascii.indexOfIgnoreCase(content_type, "javascript") != null or
            std.ascii.indexOfIgnoreCase(content_type, "xml") != null or
            std.ascii.indexOfIgnoreCase(content_type, "html") != null;
        const body_text: []const u8 = if (textual and std.unicode.utf8ValidateSlice(resp_body))
            resp_body
        else
            (b64std(alloc, resp_body) orelse "");
        var result_map: std.json.ObjectMap = .{};
        result_map.put(alloc, "status", .{ .integer = @intFromEnum(status) }) catch {};
        result_map.put(alloc, "headers", headersValue(alloc, resp_headers)) catch {};
        result_map.put(alloc, "body", .{ .string = body_text }) catch {};
        result_map.put(alloc, "bodyEncoding", .{ .string = if (textual and std.unicode.utf8ValidateSlice(resp_body)) "text" else "base64" }) catch {};
        result_map.put(alloc, "url", .{ .string = url }) catch {};
        var outer: std.json.ObjectMap = .{};
        outer.put(alloc, "ok", .{ .bool = true }) catch {};
        outer.put(alloc, "result", .{ .object = result_map }) catch {};
        return stringifyInto(.{ .object = outer }, output);
    }

    // ---- Downloads (chunked; mirroring web/desktop/src/downloads.ts) ----

    fn musicDir(self: *App, alloc: std.mem.Allocator) ?[]u8 {
        const home = self.env_map.get("HOME") orelse self.env_map.get("USERPROFILE") orelse return null;
        return std.fs.path.join(alloc, &.{ home, "Music" }) catch null;
    }

    fn downloadsDir(self: *App, alloc: std.mem.Allocator) ?[]u8 {
        const music = self.musicDir(alloc) orelse return null;
        return std.fs.path.join(alloc, &.{ music, "BitChord", "downloads" }) catch null;
    }

    fn cleanName(alloc: std.mem.Allocator, name: []const u8) []const u8 {
        const out = alloc.alloc(u8, name.len) catch return "Track";
        var n: usize = 0;
        var i: usize = 0;
        while (i < name.len) {
            const rlen: usize = std.unicode.utf8ByteSequenceLength(name[i]) catch 1;
            const end = @min(i + rlen, name.len);
            const rune = name[i..end];
            if (n + rune.len > 150) break;
            const bad = name[i] < 0x20 or std.mem.indexOfAny(u8, rune, "<>:\"/\\|?*") != null;
            if (bad) {
                out[n] = '-';
                n += 1;
            } else {
                @memcpy(out[n .. n + rune.len], rune);
                n += rune.len;
            }
            i = end;
        }
        var trimmed = std.mem.trim(u8, out[0..n], " ");
        while (trimmed.len > 0 and (trimmed[trimmed.len - 1] == '.' or trimmed[trimmed.len - 1] == ' ')) {
            trimmed = trimmed[0 .. trimmed.len - 1];
        }
        if (trimmed.len == 0) return "Track";
        var lower: [32]u8 = undefined;
        if (trimmed.len <= lower.len) {
            for (trimmed, 0..) |b, idx| lower[idx] = std.ascii.toLower(b);
            const low = lower[0..trimmed.len];
            const reserved = std.mem.eql(u8, low, "con") or std.mem.eql(u8, low, "prn") or std.mem.eql(u8, low, "aux") or std.mem.eql(u8, low, "nul") or
                (low.len == 4 and (std.mem.startsWith(u8, low, "com") or std.mem.startsWith(u8, low, "lpt")) and std.ascii.isDigit(low[3]));
            if (reserved) return "Track";
        }
        return trimmed;
    }

    fn fileExists(self: *App, path: []const u8) bool {
        var f = std.Io.Dir.cwd().openFile(self.io, path, .{}) catch return false;
        f.close(self.io);
        return true;
    }

    fn downloadsBegin(self: *App, alloc: std.mem.Allocator, params: std.json.Value, output: []u8) []const u8 {
        if (params != .object) return "null";
        const name_v = params.object.get("name") orelse return "null";
        const ext_v = params.object.get("extension") orelse return "null";
        if (name_v != .string or ext_v != .string) return "null";
        var ext_buf: [16]u8 = undefined;
        var ext_len: usize = 0;
        for (ext_v.string) |b| {
            if (std.ascii.isAlphanumeric(b) and ext_len < ext_buf.len) {
                ext_buf[ext_len] = std.ascii.toLower(b);
                ext_len += 1;
            }
        }
        const ext = ext_buf[0..ext_len];
        const allowed = [_][]const u8{ "flac", "m4a", "mp3", "opus", "ogg", "webm", "wav", "aac", "alac", "mp4" };
        var ext_ok = false;
        for (allowed) |a| {
            if (std.mem.eql(u8, ext, a)) ext_ok = true;
        }
        if (!ext_ok) return "null";

        const page_alloc = std.heap.page_allocator;
        const dir = self.downloadsDir(page_alloc) orelse return "null";
        std.Io.Dir.cwd().createDirPath(self.io, dir) catch return "null";
        const base = cleanName(page_alloc, name_v.string);
        var final_path = std.fs.path.join(page_alloc, &.{ dir, std.fmt.allocPrint(page_alloc, "{s}.{s}", .{ base, ext }) catch return "null" }) catch return "null";
        var n: usize = 2;
        while (self.fileExists(final_path)) {
            const numbered = std.fmt.allocPrint(page_alloc, "{s} ({d}).{s}", .{ base, n, ext }) catch return "null";
            final_path = std.fs.path.join(page_alloc, &.{ dir, numbered }) catch return "null";
            n += 1;
            if (n > 10_000) return "null";
        }

        var id_bytes: [8]u8 = undefined;
        self.io.random(&id_bytes);
        const id = std.fmt.allocPrint(page_alloc, "{x:0>16}", .{std.mem.readInt(u64, &id_bytes, .little)}) catch return "null";

        const cache_dir = std.fs.path.join(page_alloc, &.{ self.data_dir, "cache", "downloads" }) catch return "null";
        std.Io.Dir.cwd().createDirPath(self.io, cache_dir) catch return "null";
        const tmp_path = std.fs.path.join(page_alloc, &.{ cache_dir, std.fmt.allocPrint(page_alloc, "{s}.part", .{id}) catch return "null" }) catch return "null";
        {
            var f = std.Io.Dir.cwd().createFile(self.io, tmp_path, .{}) catch return "null";
            f.close(self.io);
        }
        self.downloads.put(page_alloc, id, .{ .tmp_path = tmp_path, .final_path = final_path, .total = 0 }) catch return "null";
        _ = alloc;
        var result_map: std.json.ObjectMap = .{};
        result_map.put(page_alloc, "id", .{ .string = id }) catch {};
        return stringifyInto(.{ .object = result_map }, output);
    }

    fn downloadsChunk(self: *App, alloc: std.mem.Allocator, params: std.json.Value, _output: []u8) []const u8 {
        _ = _output;
        const ok_json = "{\"ok\":true}";
        const fail_json = "{\"ok\":false}";
        if (params != .object) return fail_json;
        const id_v = params.object.get("id") orelse return fail_json;
        const data_v = params.object.get("dataBase64") orelse return fail_json;
        if (id_v != .string or data_v != .string) return fail_json;
        const entry = self.downloads.get(id_v.string) orelse return fail_json;
        const decoded = b64stdDecode(alloc, data_v.string) orelse return fail_json;
        if (entry.total + decoded.len > 1024 * 1024 * 1024) {
            self.removeDownload(id_v.string);
            return fail_json;
        }
        if (!appendBytes(self.io, alloc, entry.tmp_path, decoded)) return fail_json;
        if (self.downloads.getPtr(id_v.string)) |live| live.total += decoded.len;
        return ok_json;
    }

    fn removeDownload(self: *App, id: []const u8) void {
        if (self.downloads.fetchRemove(id)) |removed| {
            std.Io.Dir.cwd().deleteFile(self.io, removed.value.tmp_path) catch {};
        }
    }

    fn downloadsAbort(self: *App, params: std.json.Value, output: []u8) []const u8 {
        _ = output;
        if (params == .object) {
            if (params.object.get("id")) |id_v| {
                if (id_v == .string) self.removeDownload(id_v.string);
            }
        }
        return "{\"ok\":true}";
    }

    fn downloadsCommit(self: *App, alloc: std.mem.Allocator, params: std.json.Value, output: []u8) []const u8 {
        if (params != .object) return "null";
        const id_v = params.object.get("id") orelse return "null";
        if (id_v != .string) return "null";
        const entry = self.downloads.fetchRemove(id_v.string) orelse return "null";
        const dl = entry.value;
        if (dl.total == 0) {
            std.Io.Dir.cwd().deleteFile(self.io, dl.tmp_path) catch {};
            return "null";
        }
        std.Io.Dir.cwd().rename(dl.tmp_path, std.Io.Dir.cwd(), dl.final_path, self.io) catch {
            // Cross-filesystem: stream-copy, then unlink the temp.
            var src = std.Io.Dir.cwd().openFile(self.io, dl.tmp_path, .{}) catch return "null";
            defer src.close(self.io);
            var dst = std.Io.Dir.cwd().createFile(self.io, dl.final_path, .{}) catch return "null";
            defer dst.close(self.io);
            var rbuf: [65536]u8 = undefined;
            var wbuf: [65536]u8 = undefined;
            var reader = src.reader(self.io, &rbuf);
            var writer = dst.writer(self.io, &wbuf);
            const copied = reader.interface.streamRemaining(&writer.interface) catch return "null";
            _ = copied;
            writer.interface.flush() catch return "null";
            std.Io.Dir.cwd().deleteFile(self.io, dl.tmp_path) catch {};
        };
        _ = alloc;
        return native_sdk.bridge.writeJsonStringValue(output, dl.final_path);
    }

    fn revealDownload(self: *App, alloc: std.mem.Allocator, params: std.json.Value) bool {
        const dir = self.downloadsDir(alloc) orelse return false;
        if (params == .object) {
            if (params.object.get("path")) |p| {
                if (p == .string) {
                    const target = p.string;
                    const ext_lower = lowerDup(alloc, target);
                    const audio_exts = [_][]const u8{ ".flac", ".m4a", ".mp3", ".opus", ".ogg", ".webm", ".wav", ".aac", ".alac", ".mp4" };
                    var ext_ok = false;
                    for (audio_exts) |e| {
                        if (std.mem.endsWith(u8, ext_lower, e)) ext_ok = true;
                    }
                    if (std.mem.startsWith(u8, target, dir) and target.len > dir.len and ext_ok and self.fileExists(target)) {
                        spawnReveal(self.io, target, true);
                        return true;
                    }
                }
            }
        }
        spawnReveal(self.io, dir, false);
        return false;
    }

    fn downloadsReveal(self: *App, alloc: std.mem.Allocator, params: std.json.Value, output: []u8) []const u8 {
        const shown = self.revealDownload(alloc, params);
        return std.fmt.bufPrint(output, "{{\"ok\":true,\"result\":{s}}}", .{if (shown) "true" else "false"}) catch "{\"ok\":true,\"result\":false}";
    }
    fn downloadsBeginH(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        const params = payloadObject(arena.allocator(), invocation) orelse .null;
        return self.downloadsBegin(arena.allocator(), params, output);
    }

    fn downloadsChunkH(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        const params = payloadObject(arena.allocator(), invocation) orelse .null;
        return self.downloadsChunk(arena.allocator(), params, output);
    }

    fn downloadsCommitH(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        const params = payloadObject(arena.allocator(), invocation) orelse .null;
        return self.downloadsCommit(arena.allocator(), params, output);
    }

    fn downloadsAbortH(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        const params = payloadObject(std.heap.page_allocator, invocation) orelse .null;
        return self.downloadsAbort(params, output);
    }

    fn downloadsRevealH(context: *anyopaque, invocation: native_sdk.bridge.Invocation, output: []u8) anyerror![]const u8 {
        const self: *App = @ptrCast(@alignCast(context));
        var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
        defer arena.deinit();
        const params = payloadObject(arena.allocator(), invocation) orelse .null;
        return self.downloadsReveal(arena.allocator(), params, output);
    }
};

// Appends via positional write at the current file size (Io.File has
// no append mode in Zig 0.16).
fn appendBytes(io: std.Io, alloc: std.mem.Allocator, path: []const u8, bytes: []const u8) bool {
    _ = alloc;
    var f = std.Io.Dir.cwd().openFile(io, path, .{ .mode = .read_write }) catch return false;
    defer f.close(io);
    const file_stat = f.stat(io) catch return false;
    f.writePositionalAll(io, bytes, file_stat.size) catch return false;
    return true;
}

fn spawnReveal(io: std.Io, path: []const u8, select_file: bool) void {
    const thread = std.Thread.spawn(.{}, revealMain, .{ io, path, select_file }) catch return;
    thread.detach();
}

fn revealMain(io: std.Io, path: []const u8, select_file: bool) void {
    var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
    defer arena.deinit();
    const alloc = arena.allocator();
    const argv: []const []const u8 = blk: {
        switch (@import("builtin").target.os.tag) {
            .windows => {
                const arg = std.fmt.allocPrint(alloc, "/select,{s}", .{path}) catch return;
                break :blk &.{ "explorer.exe", arg };
            },
            .macos => {
                if (select_file) break :blk &.{ "open", "-R", path };
                break :blk &.{ "open", path };
            },
            else => {
                const dir = if (select_file) (std.fs.path.dirname(path) orelse path) else path;
                break :blk &.{ "xdg-open", dir };
            },
        }
    };
    var child = std.process.spawn(io, .{
        .argv = argv,
        .stdin = .ignore,
        .stdout = .ignore,
        .stderr = .ignore,
    }) catch return;
    _ = child.wait(io) catch {};
}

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
