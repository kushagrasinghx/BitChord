// The configuration of the app, which `mygo dev` and `mygo build` evaluate with
// Bun, of the command running. The development app (`mygo dev`) opens links of a
// scheme of its own, for the installed app to keep bitchord:// links.
//
// BitChord targets Windows for now: build with
//   go tool mygo build -platform windows/amd64
// There's no `updates` section: the updater stays off until BitChord publishes
// signed releases of its own (see internal/app/app.go).
export default ({ command }: { command: string }) => ({
  name: "BitChord",
  identifier: "in.kushagrasingh.bitchord",
  slug: "bitchord",
  version: "0.1.0",
  out: "build",
  urlSchemes: [command === "dev" ? "bitchord-dev" : "bitchord"],
});
