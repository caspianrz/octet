# Android trust anchors use legacy hash filenames. Load the certificates
# individually so OpenSSL does not depend on its hashed-directory naming.
set(source src/session_impl.cpp)
file(READ "${source}" content)
if(NOT content MATCHES "octet_android_trust")
    string(PREPEND content "#ifdef __ANDROID__\n#include <dirent.h>\n#endif\n")
    string(REPLACE "m_ssl_ctx.set_default_verify_paths(ec);"
        [=[m_ssl_ctx.set_default_verify_paths(ec);
#if defined(__ANDROID__) && defined(TORRENT_USE_OPENSSL)
        // octet_android_trust
        for (auto const* directory : {"/apex/com.android.conscrypt/cacerts",
                                      "/system/etc/security/cacerts"})
        {
            auto* entries = opendir(directory);
            if (!entries) continue;
            bool loaded = false;
            while (auto* entry = readdir(entries))
            {
                if (entry->d_name[0] == '.') continue;
                m_ssl_ctx.load_verify_file(std::string(directory) + "/" + entry->d_name, ec);
                loaded |= !ec;
            }
            closedir(entries);
            if (loaded) break;
        }
#endif]=] content "${content}")
    file(WRITE "${source}" "${content}")
endif()

# OpenSSL 4 makes ASN1_STRING opaque and returns const subject data.
set(source src/torrent.cpp)
file(READ "${source}" content)
if(content MATCHES "domain->type")
    string(REPLACE "domain->type" "ASN1_STRING_type(domain)" content "${content}")
    string(REPLACE "domain->length" "ASN1_STRING_length(domain)" content "${content}")
    string(REPLACE "domain->data" "ASN1_STRING_get0_data(domain)" content "${content}")
    string(REPLACE "X509_NAME* name = X509_get_subject_name" "auto* name = X509_get_subject_name" content "${content}")
    string(REPLACE "X509_NAME_ENTRY* name_entry = X509_NAME_get_entry" "auto* name_entry = X509_NAME_get_entry" content "${content}")
    string(REPLACE "ASN1_STRING* common_name" "ASN1_STRING const* common_name" content "${content}")
    string(REPLACE "common_name->length" "ASN1_STRING_length(common_name)" content "${content}")
    string(REPLACE "common_name->data" "ASN1_STRING_get0_data(common_name)" content "${content}")
    file(WRITE "${source}" "${content}")
endif()
