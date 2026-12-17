package app.rmp

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

/** Validate every manifest, segment, subtitle and key before Media3 chooses a protocol. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ScopedDataSource(private val target:DataSource,private val selected:Set<String>):DataSource by target {
    override fun open(dataSpec:DataSpec):Long {
        if(!RouteManager.canRead(dataSpec.uri.toString(),selected)) throw IOException("Blocked media protocol")
        return target.open(dataSpec)
    }
}
