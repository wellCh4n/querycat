package io.querycat

/** SQL functions registered on the querycat connection. */
object PageFunctions {

  /**
   * CSS-style class matching: true if the given `class` attribute value
   * (a whitespace-separated list) contains [className].
   */
  @JvmStatic
  fun hasClass(classAttr: String?, className: String?): Boolean {
    if (classAttr == null || className == null) {
      return false
    }
    return classAttr.trim().split(Regex("\\s+")).any { it == className }
  }
}
