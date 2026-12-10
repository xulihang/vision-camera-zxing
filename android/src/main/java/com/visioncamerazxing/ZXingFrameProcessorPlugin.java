package com.visioncamerazxing;

import android.media.Image;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.ResultPoint;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.GenericMultipleBarcodeReader;
import com.mrousavy.camera.core.FrameInvalidError;
import com.mrousavy.camera.frameprocessors.Frame;
import com.mrousavy.camera.frameprocessors.FrameProcessorPlugin;
import com.mrousavy.camera.frameprocessors.VisionCameraProxy;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class ZXingFrameProcessorPlugin extends FrameProcessorPlugin {
  ZXingFrameProcessorPlugin(@NonNull VisionCameraProxy proxy, @Nullable Map<String, Object> options) {super();}

  /** A reader and the hints it was last given; readers are not thread-safe. */
  private static final class Decoder {
    final MultiFormatReader reader = new MultiFormatReader();
    final GenericMultipleBarcodeReader multipleReader = new GenericMultipleBarcodeReader(reader);
    Map<DecodeHintType, Object> hints;

    void setHints(Map<DecodeHintType, Object> hints) {
      if (!Objects.equals(hints, this.hints)) {
        reader.setHints(hints);
        this.hints = hints;
      }
    }
  }

  // Every camera runs its frame processor on its own thread.
  private static final ThreadLocal<Decoder> decoders = new ThreadLocal<Decoder>() {
    @Override
    protected Decoder initialValue() {
      return new Decoder();
    }
  };

  @Nullable
  @Override
  public Object callback(@NonNull Frame frame, @Nullable Map<String, Object> arguments) {
    List<Object> array = new ArrayList<>();
    boolean multiple = arguments != null && Boolean.TRUE.equals(arguments.get("multiple"));
    try {
      int frameWidth = frame.getWidth();
      int frameHeight = frame.getHeight();
      int left = clamp(intArg(arguments, "cropX", 0), 0, frameWidth - 1);
      int top = clamp(intArg(arguments, "cropY", 0), 0, frameHeight - 1);
      int width = clamp(intArg(arguments, "cropWidth", frameWidth), 1, frameWidth - left);
      int height = clamp(intArg(arguments, "cropHeight", frameHeight), 1, frameHeight - top);

      Image.Plane plane = frame.getImage().getPlanes()[0];
      byte[] luminance = copyLuminance(plane.getBuffer(), plane.getRowStride(), plane.getPixelStride(),
        left, top, width, height);
      PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
        luminance, width, height, 0, 0, width, height, false
      );
      BinaryBitmap binaryBitmap = new BinaryBitmap(new HybridBinarizer(source));

      Decoder decoder = decoders.get();
      Map<DecodeHintType, Object> hints = hints(arguments);
      decoder.setHints(hints);
      try {
        Result[] results = multiple
          ? decoder.multipleReader.decodeMultiple(binaryBitmap, hints)
          : new Result[] {decoder.reader.decodeWithState(binaryBitmap)};
        for (Result result : results) {
          array.add(Utils.wrapResults(offset(result, left, top)).toHashMap());
        }
      } catch (NotFoundException e) {
      } finally {
        decoder.reader.reset();
      }
    } catch (FrameInvalidError e) {
      throw new RuntimeException(e);
    }
    return array;
  }

  /**
   * Copies a rectangle of the Y plane into a tight width x height array. Many
   * devices pad each row of the plane, so it must be read row by row with the
   * plane's row stride; read as one block, the image shears down the frame.
   */
  static byte[] copyLuminance(ByteBuffer buffer, int rowStride, int pixelStride,
                              int left, int top, int width, int height) {
    byte[] out = new byte[width * height];
    ByteBuffer plane = buffer.duplicate();
    for (int y = 0; y < height; y++) {
      int row = (top + y) * rowStride + left * pixelStride;
      if (pixelStride == 1) {
        plane.position(row);
        plane.get(out, y * width, width);
      } else {
        for (int x = 0; x < width; x++) out[y * width + x] = plane.get(row + x * pixelStride);
      }
    }
    return out;
  }

  @Nullable
  private static Map<DecodeHintType, Object> hints(@Nullable Map<String, Object> arguments) {
    if (arguments == null) return null;
    Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
    Object formats = arguments.get("formats");
    if (formats instanceof List) {
      List<BarcodeFormat> possible = new ArrayList<>();
      for (Object name : (List<?>) formats) {
        try {
          possible.add(BarcodeFormat.valueOf(String.valueOf(name)));
        } catch (IllegalArgumentException e) {
          // an unknown name does not narrow the search
        }
      }
      if (!possible.isEmpty()) hints.put(DecodeHintType.POSSIBLE_FORMATS, possible);
    }
    if (Boolean.TRUE.equals(arguments.get("tryHarder"))) hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
    return hints.isEmpty() ? null : hints;
  }

  /** The result with its points moved from the crop into the frame's coordinates. */
  private static Result offset(Result result, int left, int top) {
    ResultPoint[] points = result.getResultPoints();
    if ((left == 0 && top == 0) || points == null) return result;
    ResultPoint[] moved = new ResultPoint[points.length];
    for (int i = 0; i < points.length; i++) {
      moved[i] = points[i] == null ? null : new ResultPoint(points[i].getX() + left, points[i].getY() + top);
    }
    Result out = new Result(result.getText(), result.getRawBytes(), result.getNumBits(), moved,
      result.getBarcodeFormat(), result.getTimestamp());
    out.putAllMetadata(result.getResultMetadata());
    return out;
  }

  private static int intArg(@Nullable Map<String, Object> arguments, String key, int fallback) {
    Object value = arguments == null ? null : arguments.get(key);
    return value instanceof Number ? ((Number) value).intValue() : fallback;
  }

  private static int clamp(int value, int min, int max) {
    return Math.max(min, Math.min(max, value));
  }
}
