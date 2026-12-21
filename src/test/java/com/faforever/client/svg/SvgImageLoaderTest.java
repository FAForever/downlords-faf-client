package com.faforever.client.svg;

import com.faforever.client.test.PlatformTest;
import javafx.scene.image.Image;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

public class SvgImageLoaderTest extends PlatformTest {

  private static final String SVG = """
      <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10" fill="#ff0000"/></svg>""";

  @BeforeAll
  public static void installLoader() {
    SvgImageLoaderFactory.install();
  }

  @Test
  public void testSvgIsRendered() {
    Image image = new Image(new ByteArrayInputStream(SVG.getBytes(StandardCharsets.UTF_8)));

    assertFalse(image.isError(), () -> "SVG could not be loaded: " + image.getException());
    assertEquals(0xffff0000, image.getPixelReader().getArgb((int) image.getWidth() / 2, (int) image.getHeight() / 2));
  }
}
