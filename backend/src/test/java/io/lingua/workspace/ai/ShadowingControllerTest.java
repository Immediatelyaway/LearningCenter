package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.lingua.workspace.common.ApiException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

class ShadowingControllerTest {
    private static byte[] wave(int frames,int sample) {
        var data=ByteBuffer.allocate(44+frames*2).order(ByteOrder.LITTLE_ENDIAN);
        data.putInt(0x46464952).putInt(36+frames*2).putInt(0x45564157).putInt(0x20746d66)
                .putInt(16).putShort((short)1).putShort((short)1).putInt(16000).putInt(32000)
                .putShort((short)2).putShort((short)16).putInt(0x61746164).putInt(frames*2);
        while(data.hasRemaining()) data.putShort((short)sample);
        return data.array();
    }

    @Test
    void onlyAcceptsBoundedMonoPcm() {
        assertThat(ShadowingController.validate(wave(4000,170))).isEqualTo(250);
        assertThat(ShadowingController.validate(wave(720000,-1234))).isEqualTo(45000);
        for(byte[] bad : new byte[][] {new byte[2],wave(3999,500),wave(720001,500)}) {
            assertThatThrownBy(()->ShadowingController.validate(bad)).isInstanceOf(ApiException.class);
        }
        for(int offset : new int[]{0,4,8,12,16,20,22,24,28,32,34,36,40}) {
            byte[] broken=wave(16000,500);
            broken[offset]^=5;
            assertThatThrownBy(()->ShadowingController.validate(broken)).isInstanceOf(ApiException.class);
        }
        assertThatThrownBy(()->ShadowingController.validate(wave(16000,0)))
                .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("NO_SPEECH"));
    }
}
