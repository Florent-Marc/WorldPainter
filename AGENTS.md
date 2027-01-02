# WorldPainter Rust migration

- Prioritize base terrain and editor features on `migration/rust-engine`. Roads are secondary.
- Start in `native/terrain-core` for terrain logic and `native/desktop` for UI. Use the Java version as the reference for behavior and compatibility. Prioritize direct ports of existing features.
- Read targeted files and excerpts. Keep tool output to relevant errors and result summaries. Run focused tests first.
- Reply in concise French. Report the result, tests, and blockers. Keep longer details in the repository when needed.
