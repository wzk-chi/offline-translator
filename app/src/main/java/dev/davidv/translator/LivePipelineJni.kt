/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator

/** GPU capture and overlay presentation for screen translation. */
internal object LivePipelineJni {
  init {
    System.loadLibrary("bindings")
  }

  /** Build a native `GlesRenderer` for the GPU present path. MUST be
   *  called on the GL render thread with its EGL GLES3 context already
   *  current. Returns a native pointer (`Long`), or 0 on failure.
   *  Release with [destroyGlRenderer] on the same thread. */
  @JvmStatic
  external fun createGlRenderer(): Long

  /** Free a renderer from [createGlRenderer]. Same-thread / context as
   *  creation. */
  @JvmStatic
  external fun destroyGlRenderer(rendererPtr: Long)

  /** Dispatch a screen acquire: GPU-render the detector gray + recognition RGBA
   *  off the captured texture and hand the frame to the background OCR worker.
   *  Non-blocking — detect/rec/translate runs off the GL thread; poll
   *  [screenAcquireState] and call [screenPresentOverlayGl] when the version bumps.
   *  Returns 1 if dispatched. */
  @JvmStatic
  external fun screenDispatchAcquire(
    pipelinePtr: Long,
    rendererPtr: Long,
    cameraTexId: Int,
    canonicalWidth: Int,
    canonicalHeight: Int,
    surfaceWidth: Int,
    surfaceHeight: Int,
    uvXform: FloatArray,
  ): Int

  /** Present the screen pipeline's resident overlay canvas straight into the
   *  currently-bound EGL window surface (the overlay TextureView): renders it if a
   *  deferred upsert left it stale, then uploads it to a texture and draws one
   *  premultiplied quad — no Bitmap, no CPU readback. Make the window surface
   *  current before calling and `eglSwapBuffers` after. Returns 1 if a frame was
   *  drawn, 0 when there's nothing to show. */
  @JvmStatic
  external fun screenPresentOverlayGl(
    pipelinePtr: Long,
    rendererPtr: Long,
    canonicalWidth: Int,
    canonicalHeight: Int,
    surfaceWidth: Int,
    surfaceHeight: Int,
  ): Int

  /** Acquire state for the poll loop: `(busy shl 32) or overlayVersion`. `busy`
   *  = an acquire is in flight; `overlayVersion` bumps each time the worker
   *  upserts overlays (provisional, then full). */
  @JvmStatic
  external fun screenAcquireState(pipelinePtr: Long): Long

  /** Abort an in-flight screen acquire (the screen moved). */
  @JvmStatic
  external fun screenAbortAcquire(pipelinePtr: Long)

  /** Screen-translate change detection: GPU-reads a coarse gray off the captured
   *  external texture and feeds the `LiveScreenPipeline` monitor. Returns a
   *  packed `Int`: bits 0-1 = action (0=none, 1=hide, 2=acquire), bit 8 =
   *  wants-tick (a settle deadline is armed / an acquire is in flight → poll on a
   *  timer). Cheap (no overlay readback); the heavy detect/rec runs on the worker
   *  via [screenDispatchAcquire] once an acquire is decided. */
  @JvmStatic
  external fun screenMonitorFrameGl(
    pipelinePtr: Long,
    rendererPtr: Long,
    cameraTexId: Int,
    canonicalWidth: Int,
    canonicalHeight: Int,
    uvXform: FloatArray,
    nowNs: Long,
  ): Int

  /** Timed tick for the screen monitor (no new frame): fires a pending settle so
   *  the screen settles even when the mirror stops emitting frames. Same packed
   *  `Int` as [screenMonitorFrameGl]. */
  @JvmStatic
  external fun screenMonitorTick(
    pipelinePtr: Long,
    nowNs: Long,
  ): Int
}
