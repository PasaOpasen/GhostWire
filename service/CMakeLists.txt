cmake_minimum_required(VERSION 3.16)

project(ghostwire-service LANGUAGES C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

include(GNUInstallDirs)

set(GHOSTWIRE_PRIVATE_LIBDIR "${CMAKE_INSTALL_PREFIX}/lib/ghostwire")
set(GHOSTWIRE_INSTALLED_LIBRARY "${GHOSTWIRE_PRIVATE_LIBDIR}/libghostwire.so")
set(GHOSTWIRE_DEFAULT_CONFIG "/etc/ghostwire/config.json")

add_executable(ghostwire-service ghostwire-service.c)
target_include_directories(ghostwire-service PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/../libs/ghostwire/include")
target_link_libraries(ghostwire-service PRIVATE ${CMAKE_DL_LIBS})
target_compile_definitions(ghostwire-service PRIVATE
    "GHOSTWIRE_INSTALLED_LIBRARY=\"${GHOSTWIRE_INSTALLED_LIBRARY}\""
    "GHOSTWIRE_DEFAULT_CONFIG=\"${GHOSTWIRE_DEFAULT_CONFIG}\"")
target_compile_options(ghostwire-service PRIVATE -Wall -Wextra -Wpedantic)

configure_file(ghostwire.service.in
    "${CMAKE_CURRENT_BINARY_DIR}/ghostwire.service" @ONLY)
configure_file(ghostwire.user.service.in
    "${CMAKE_CURRENT_BINARY_DIR}/ghostwire.user.service" @ONLY)

install(TARGETS ghostwire-service RUNTIME DESTINATION ${CMAKE_INSTALL_BINDIR})
install(FILES "${CMAKE_CURRENT_SOURCE_DIR}/../libs/ghostwire/libghostwire.so"
    DESTINATION lib/ghostwire
    PERMISSIONS OWNER_READ OWNER_WRITE OWNER_EXECUTE GROUP_READ GROUP_EXECUTE WORLD_READ WORLD_EXECUTE)
install(FILES "${CMAKE_CURRENT_SOURCE_DIR}/../libs/ghostwire/LICENSE"
    DESTINATION lib/ghostwire
    RENAME LICENSE)
install(FILES "${CMAKE_CURRENT_BINARY_DIR}/ghostwire.service"
    DESTINATION lib/systemd/system)
install(FILES "${CMAKE_CURRENT_BINARY_DIR}/ghostwire.user.service"
    DESTINATION lib/systemd/user
    RENAME ghostwire.service)

message(STATUS "ghostwire-service installs to ${CMAKE_INSTALL_PREFIX}")
message(STATUS "systemd units are installed, not enabled")
