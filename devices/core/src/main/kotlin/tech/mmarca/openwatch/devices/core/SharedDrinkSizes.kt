package tech.mmarca.openwatch.devices.core

/**
 * The three drink sizes the user adds with one press, as the apps connected over OpenLink share
 * them, in plain numbers, so a device family needs no OpenLink type: the link host keeps them and
 * implements this. Read from memory.
 */
fun interface SharedDrinkSizes {

    /**
     * The sizes in milliliters, in the order a watch lists them, or null while the user chose
     * none. A watch is given sizes only when there are some: without, its own are left alone.
     */
    fun quickSizesMilliliters(): List<Int>?
}
