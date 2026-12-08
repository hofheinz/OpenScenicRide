// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app

/** Switches for whole features, so one can be set aside without removing its code. */
object Features {
    /**
     * Street photos from Panoramax and KartaView (photo search, coverage check, photo rides,
     * offline photos). Off since build 21: too few good photos; rides show the landscape. The
     * code stays and comes back by setting this to true.
     */
    const val STREET_PHOTOS = false
}
