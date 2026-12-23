package splatlab.android

import com.google.ar.core.TrackingFailureReason.*
import org.junit.Assert.*
import org.junit.Test

class TrackingHintTest {
    @Test fun onlySuggestsAnAvailableUnlitTorchInLowLight() {
        assertTrue(trackingHint(INSUFFICIENT_LIGHT,true).contains("torch"))
        assertFalse(trackingHint(INSUFFICIENT_LIGHT,false).contains("torch"))
        assertTrue(trackingHint(INSUFFICIENT_FEATURES,true).contains("textured"))
        assertTrue(trackingHint(EXCESSIVE_MOTION,true).contains("slowly"))
    }
}
