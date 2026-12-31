class DirectProbe {
    static boolean direct(String host) {
        return host!=null && host.matches("ep-[a-z0-9-]+([.][a-z0-9-]+)+[.]neon[.]tech")
            && !host.contains("-pooler.");
    }
}
