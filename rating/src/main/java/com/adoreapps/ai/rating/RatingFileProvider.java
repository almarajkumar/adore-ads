package com.adoreapps.ai.rating;

import androidx.core.content.FileProvider;

/** Own subclass, so it never clashes with the app's FileProvider entry in the merged manifest. */
public class RatingFileProvider extends FileProvider {
}
