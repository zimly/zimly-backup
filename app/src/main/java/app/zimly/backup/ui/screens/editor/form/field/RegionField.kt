package app.zimly.backup.ui.screens.editor.form.field

/**
 * Optional field for an S3 region. Validates a given region against [REGION_REGEX]. `null` value
 * will validate as well (optional).
 */
class RegionField(
    errorMessage: String = "Not a valid region.",
    validate: (value: String?) -> Boolean = {
        it?.let { REGION_REGEX.matcher(it).find() } ?: true
    },
    defaultValue: String? = null,
    initialValidation: Boolean = true

) : BaseField<String?>(errorMessage, validate, defaultValue, initialValidation) {

    companion object {
        private val REGION_REGEX =
            java.util.regex.Pattern.compile("^((?!_)(?!-)[a-z_\\d-]{1,63}(?<!-)(?<!_))$", java.util.regex.Pattern.CASE_INSENSITIVE)
    }
}
