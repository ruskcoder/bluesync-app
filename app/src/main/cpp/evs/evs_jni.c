/*
 * The EVS decoder for FaceTime audio: a thin JNI bridge over the 3GPP reference decoder
 * (TS 26.443), which scripts/fetch-evs.sh puts in ./3gpp.
 *
 * One handle per remote stream. A frame is one EVS frame as an iPhone sends it: avconference
 * strips Apple's one-byte length prefixes, so each is a bare compact-format frame (its size says
 * its bit rate; 61 bytes is 24.4 kbps). Header-full frames (a ToC byte first) are taken too.
 * Frames are decoded as they arrive, the way the reference decoder's VoIP path decodes what its
 * jitter buffer hands it, minus the jitter buffer: CallAudio plays what comes, in order.
 *
 * Handles are not thread-safe; CallAudio only touches one from the protocol thread it plays on.
 */
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>

#include "options.h"
#include "prot.h"
#include "evs_rtp_payload.h"

#define TAG "EvsNative"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

typedef struct {
    Decoder_State *st;
    int frame_samples;
    /* Whether init_decoder has run, and so destroy_decoder has something to free. */
    int initialized;
} EvsDecoder;

/* Runs the decoder on whatever read_indices_from_djb left in the state: a frame, or a loss. */
static void decode_current(Decoder_State *st, float *output) {
    if (st->codec_mode == MODE1) {
        if (st->Opt_AMR_WB) {
            amr_wb_dec(st, output);
        } else {
            evs_dec(st, output, FRAMEMODE_NORMAL);
        }
    } else if (st->codec_mode == MODE2) {
        if (st->bfi == 0) {
            evs_dec(st, output, FRAMEMODE_NORMAL);
        } else if (st->bfi == 2) {
            evs_dec(st, output, FRAMEMODE_FUTURE);
        } else {
            evs_dec(st, output, FRAMEMODE_MISSING);
        }
    }
}

/* Decoded or concealed PCM for one frame, or silence while the codec mode is still unknown. */
static jshortArray finish(JNIEnv *env, EvsDecoder *d, float *output) {
    Decoder_State *st = d->st;
    short pcm[L_FRAME48k];
    if (st->codec_mode == MODE1 || st->codec_mode == MODE2) {
        syn_output(output, (short) d->frame_samples, pcm);
        if (st->ini_frame < MAX_FRAME_COUNTER) {
            st->ini_frame++;
        }
    } else {
        memset(pcm, 0, sizeof(short) * d->frame_samples);
    }
    jshortArray out = (*env)->NewShortArray(env, d->frame_samples);
    if (out != NULL) {
        (*env)->SetShortArrayRegion(env, out, 0, d->frame_samples, pcm);
    }
    return out;
}

JNIEXPORT jlong JNICALL
Java_com_ruskcoder_messages_facetime_EvsNative_open(JNIEnv *env, jobject thiz, jint sample_rate) {
    (void) env;
    (void) thiz;
    if (sample_rate != 8000 && sample_rate != 16000 && sample_rate != 32000 && sample_rate != 48000) {
        LOGW("unsupported output rate %d", sample_rate);
        return 0;
    }
    EvsDecoder *d = calloc(1, sizeof(EvsDecoder));
    Decoder_State *st = calloc(1, sizeof(Decoder_State));
    if (d == NULL || st == NULL) {
        free(d);
        free(st);
        return 0;
    }
    /* What io_ini_dec sets for the reference decoder's RTP input, before any frame is read. */
    st->cldfbAna = st->cldfbBPF = st->cldfbSyn = NULL;
    st->hFdCngDec = NULL;
    st->writeFECoffset = 0;
    st->codec_mode = 0; /* unknown until the first frame initialises the decoder */
    st->Opt_AMR_WB = 0;
    st->Opt_VOIP = 1;
    st->bitstreamformat = VOIP_RTPDUMP;
    st->sdp_hf_only = 0;
    st->amrwb_rfc4867_flag = -1;
    st->output_Fs = sample_rate;
    d->st = st;
    d->frame_samples = sample_rate / 50;
    return (jlong) (intptr_t) d;
}

JNIEXPORT jshortArray JNICALL
Java_com_ruskcoder_messages_facetime_EvsNative_decode(JNIEnv *env, jobject thiz, jlong handle, jbyteArray frame) {
    (void) thiz;
    EvsDecoder *d = (EvsDecoder *) (intptr_t) handle;
    if (d == NULL || frame == NULL) {
        return NULL;
    }
    Decoder_State *st = d->st;
    jsize size = (*env)->GetArrayLength(env, frame);
    if (size <= 0 || size > MAX_BITS_PER_FRAME / 8) {
        return NULL;
    }
    char payload[MAX_BITS_PER_FRAME / 8 + 8];
    (*env)->GetByteArrayRegion(env, frame, 0, size, (jbyte *) payload);

    /* AMR-WB IO frames are re-packed into this; EVS primary frames are read in place. */
    unsigned char unpacked[MAX_BITS_PER_FRAME / 8 + 8];
    unsigned char *frame_ptr = unpacked;
    memset(unpacked, 0, sizeof(unpacked));
    bool amrwb_io = false, following = false, q_bit = true;
    uint16_t frame_type = 0, frame_bits = 0;
    if (!evsPayload_unpackFrame(false, payload, (uint16_t) size, 0, &amrwb_io, &following,
                                &frame_type, &q_bit, &frame_ptr, &frame_bits)) {
        LOGW("not an EVS frame (%d bytes)", (int) size);
        return NULL;
    }

    if (st->codec_mode == 0) {
        /* The first frame sets the decoder up (again, if the last one left the mode unknown). */
        if (d->initialized) {
            destroy_decoder(st);
        }
        st->ini_frame = 0;
        st->prev_use_partial_copy = 0;
        init_decoder(st);
        d->initialized = 1;
        read_indices_from_djb(st, frame_ptr, frame_bits, amrwb_io, frame_type, q_bit, 0, 0);
    } else {
        read_indices_from_djb(st, frame_ptr, frame_bits, amrwb_io, frame_type, q_bit, 0, 0);
    }

    float output[L_FRAME48k];
    memset(output, 0, sizeof(output));
    decode_current(st, output);
    return finish(env, d, output);
}

JNIEXPORT void JNICALL
Java_com_ruskcoder_messages_facetime_EvsNative_close(JNIEnv *env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    EvsDecoder *d = (EvsDecoder *) (intptr_t) handle;
    if (d == NULL) {
        return;
    }
    if (d->initialized) {
        destroy_decoder(d->st);
    }
    free(d->st);
    free(d);
}
