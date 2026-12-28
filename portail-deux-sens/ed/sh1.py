def sub(s,a,b,n=1):
    assert s.count(a)==n,(s.count(a),a[:100]); return s.replace(a,b)
s=open("Shift.java").read()
if "void spread(" not in s:
    s=sub(s,'''    /** The nearest chunk, then the next one. */
    private void next() {''','''    /** Sends these one after the other over the next tick: all in one frame, the game would stutter. */
    void spread(List<List<Packet<? super ClientGamePacketListener>>> parts) {
        loop.execute(() -> {
            parts.forEach(part -> slow.add(new ClientboundBundlePacket(part)));
            if (!spreading) part();
        });
    }

    private void part() {
        spreading = false;
        if (slow.isEmpty() || context.isRemoved() || !context.channel().isActive()) return;
        write(slow.poll());
        context.flush();
        if (slow.isEmpty()) return;
        spreading = true;
        loop.schedule(this::part, Math.max(1500, 42000 / (slow.size() + 1)), java.util.concurrent.TimeUnit.MICROSECONDS);
    }

    /** What is newer must not be overtaken by it. */
    private void hurry() {
        while (!slow.isEmpty()) write(slow.poll());
    }

    private void write(ClientboundBundlePacket b) {
        try {
            tell(context, b, context.voidPromise());
        } catch (Exception e) {
            log.log(Level.WARNING, "shift", e);
        }
    }

    private static boolean onMap(Object message) {
        if (message instanceof ClientboundBundlePacket b) {
            for (Packet<?> q : b.subPackets()) if (onMap(q)) return true;
            return false;
        }
        return message instanceof ClientboundLevelChunkWithLightPacket || message instanceof ClientboundLightUpdatePacket || message instanceof ClientboundForgetLevelChunkPacket
                || message instanceof ClientboundBlockUpdatePacket || message instanceof ClientboundBlockEntityDataPacket || message instanceof ClientboundSectionBlocksUpdatePacket;
    }

    /** The nearest chunk, then the next one. */
    private void next() {''')
    s=sub(s,'''    public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) throws Exception {
''','''    public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) throws Exception {
        if (!slow.isEmpty() && onMap(message)) hurry();
        tell(ctx, message, promise);
    }

    private void tell(ChannelHandlerContext ctx, Object message, ChannelPromise promise) throws Exception {
''')
    s=sub(s,'''    private boolean settling;
''','''    private boolean settling;
    private final java.util.ArrayDeque<ClientboundBundlePacket> slow = new java.util.ArrayDeque<>();
    private boolean spreading;
''')
    s=sub(s,'''    void reset() {
        in = By.NONE;
        loop.execute(() -> forget());''','''    void reset() {
        in = By.NONE;
        loop.execute(() -> {
            hurry();
            forget();
        });''')
    s=sub(s,'''        spared.clear();
        stale.clear();
    }

    /** Sends''','''        spared.clear();
        stale.clear();
        slow.clear();
    }

    /** Sends''')
    open("Shift.java","w").write(s)
