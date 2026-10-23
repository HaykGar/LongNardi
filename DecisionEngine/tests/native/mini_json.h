// Minimal JSON reader for the native tests (golden fixtures). Header-only, no
// dependencies: enough of RFC 8259 for the files we check in (objects, arrays,
// strings with simple escapes, numbers, true/false/null). Throws on bad input.
#pragma once

#include <cstdlib>
#include <map>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace mini_json
{

struct Value
{
    enum class Kind { Null, Bool, Number, String, Array, Object };
    Kind kind = Kind::Null;
    bool b = false;
    double num = 0;
    std::string str;
    std::vector<Value> arr;
    std::map<std::string, Value> obj;

    bool is_null() const { return kind == Kind::Null; }
    bool has(const std::string& k) const { return kind == Kind::Object && obj.count(k) > 0; }
    const Value& operator[](const std::string& k) const
    {
        auto it = obj.find(k);
        if(kind != Kind::Object || it == obj.end())
            throw std::runtime_error("json: missing key '" + k + "'");
        return it->second;
    }
    const Value& operator[](size_t i) const
    {
        if(kind != Kind::Array || i >= arr.size())
            throw std::runtime_error("json: index out of range");
        return arr[i];
    }
    size_t size() const { return kind == Kind::Array ? arr.size() : obj.size(); }
    int as_int() const { return static_cast<int>(num); }
};

class Parser
{
  public:
    explicit Parser(const std::string& s) : _s(s) {}

    Value parse()
    {
        Value v = value();
        ws();
        if(_i != _s.size())
            fail("trailing characters");
        return v;
    }

  private:
    const std::string& _s;
    size_t _i = 0;

    [[noreturn]] void fail(const char* what)
    {
        throw std::runtime_error(std::string("json: ") + what + " at offset " + std::to_string(_i));
    }
    void ws()
    {
        while(_i < _s.size() && (_s[_i] == ' ' || _s[_i] == '\n' || _s[_i] == '\r' || _s[_i] == '\t'))
            ++_i;
    }
    bool lit(const char* w)
    {
        size_t n = std::char_traits<char>::length(w);
        if(_s.compare(_i, n, w) != 0)
            return false;
        _i += n;
        return true;
    }
    Value value()
    {
        ws();
        if(_i >= _s.size())
            fail("unexpected end");
        Value v;
        char c = _s[_i];
        if(c == '{')
        {
            v.kind = Value::Kind::Object;
            ++_i;
            ws();
            if(_s[_i] == '}') { ++_i; return v; }
            for(;;)
            {
                ws();
                if(_s[_i] != '"')
                    fail("expected key");
                std::string k = string();
                ws();
                if(_s[_i++] != ':')
                    fail("expected ':'");
                v.obj[k] = value();
                ws();
                if(_s[_i] == ',') { ++_i; continue; }
                if(_s[_i] == '}') { ++_i; return v; }
                fail("expected ',' or '}'");
            }
        }
        if(c == '[')
        {
            v.kind = Value::Kind::Array;
            ++_i;
            ws();
            if(_s[_i] == ']') { ++_i; return v; }
            for(;;)
            {
                v.arr.push_back(value());
                ws();
                if(_s[_i] == ',') { ++_i; continue; }
                if(_s[_i] == ']') { ++_i; return v; }
                fail("expected ',' or ']'");
            }
        }
        if(c == '"')
        {
            v.kind = Value::Kind::String;
            v.str = string();
            return v;
        }
        if(lit("true")) { v.kind = Value::Kind::Bool; v.b = true; return v; }
        if(lit("false")) { v.kind = Value::Kind::Bool; return v; }
        if(lit("null")) return v;
        const char* start = _s.c_str() + _i;
        char* end = nullptr;
        v.num = std::strtod(start, &end);
        if(end == start)
            fail("bad value");
        v.kind = Value::Kind::Number;
        _i += static_cast<size_t>(end - start);
        return v;
    }
    std::string string()
    {
        ++_i; // opening quote
        std::string out;
        while(_i < _s.size() && _s[_i] != '"')
        {
            char c = _s[_i++];
            if(c != '\\') { out += c; continue; }
            char e = _s[_i++];
            switch(e)
            {
                case 'n': out += '\n'; break;
                case 't': out += '\t'; break;
                case 'r': out += '\r'; break;
                case 'b': out += '\b'; break;
                case 'f': out += '\f'; break;
                case 'u':
                {
                    unsigned cp = static_cast<unsigned>(std::stoul(_s.substr(_i, 4), nullptr, 16));
                    _i += 4;
                    // UTF-8 encode (BMP only; the fixtures use plain ASCII + a few symbols).
                    if(cp < 0x80) out += static_cast<char>(cp);
                    else if(cp < 0x800)
                    {
                        out += static_cast<char>(0xC0 | (cp >> 6));
                        out += static_cast<char>(0x80 | (cp & 0x3F));
                    }
                    else
                    {
                        out += static_cast<char>(0xE0 | (cp >> 12));
                        out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
                        out += static_cast<char>(0x80 | (cp & 0x3F));
                    }
                    break;
                }
                default: out += e; // \" \\ \/
            }
        }
        if(_i >= _s.size())
            fail("unterminated string");
        ++_i; // closing quote
        return out;
    }
};

inline Value parse(const std::string& s) { return Parser(s).parse(); }

} // namespace mini_json
