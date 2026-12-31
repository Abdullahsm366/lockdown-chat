package chat.lockdown.core

/** For trying the search on a real or simulated network: java ... FindMainKt my-ip/bits gateway [sweep] */
fun main(a: Array<String>) {
    val nets = listOf(MyNet(a[0].substringBefore('/'), a[0].substringAfter('/').toInt())); val book = ServerBook(); val t0 = System.currentTimeMillis()
    val f = ServerFinder({}) { b, live -> synchronized(book) { if (book.signed(b, live, System.currentTimeMillis())) println("${System.currentTimeMillis() - t0} ms ${if (live) "answered" else "announced"} ${b.name}") } }.start()
    f.ask(ServerFinder.first(nets, listOf(a[1]), emptyList())); Thread.sleep(1500)
    if ("sweep" in a) f.ask(ServerFinder.sweep(nets))
    Thread.sleep(if ("listen" in a) 14000 else 4000)
    synchronized(book) { book.list(emptyList(), nets, System.currentTimeMillis()).forEach { println("  ${it.name} -> ${it.hosts} ${it.trust}") } }
    println("done"); f.close()
}
