package com.xrero.office.home

import androidx.core.content.FileProvider

/**
 * Home's Share for the app's own documents (ui module manifest, authority `${applicationId}.ui.files`, paths
 * res/xml/xr_home_file_paths.xml = files/Documents only). A subclass of its own, so the manifest merger never
 * confuses it with another module's FileProvider.
 */
class HomeFileProvider : FileProvider()
