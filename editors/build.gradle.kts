// Install-time asset pack "editors" (plan section 5): the ONLYOFFICE 21.0 web editors, x2t WebAssembly, fonts and
// templates under assets/web. Installed together with the app and read through AssetManager like the app's own
// assets, so WebViewAssetLoader serves it unchanged. A separate pack from day 1, so rarely used parts can later move
// to a fast-follow pack without restructuring.
plugins {
    alias(libs.plugins.android.asset.pack)
}

assetPack {
    packName.set("editors")
    dynamicDelivery {
        deliveryType.set("install-time")
    }
}
